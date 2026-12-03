param(
    [ValidateSet('microservices','monolith')][string]$Mode='microservices',
    [string]$BaseUrl='http://127.0.0.1:8090',
    [ValidateRange(1,2000)][int]$Rate=100,
    [ValidateRange(1,3600)][int]$Seconds=60,
    [ValidateRange(1,900)][int]$WarmupSeconds=120,
    [ValidateRange(1,1000000)][int]$HotSet=15000,
    [ValidateSet('catalog','detail','list')][string]$Workload='catalog'
)
$ErrorActionPreference='Stop'
Push-Location (Split-Path $PSScriptRoot -Parent)
$keys=@('MODE','BASE_URL','RATE','SECONDS','HOT_SET','WORKLOAD','BENCHMARK_PHASE')
$previous=@{}
foreach($key in $keys) { $previous[$key]=[Environment]::GetEnvironmentVariable($key,'Process') }
try {
    $env:MODE=$Mode;$env:BASE_URL=$BaseUrl;$env:RATE=[string]$Rate
    $env:HOT_SET=[string]$HotSet;$env:WORKLOAD=$Workload
    $env:BENCHMARK_PHASE='warmup';$env:SECONDS=[string]$WarmupSeconds
    Write-Output "Unmeasured preparation: $Mode, $WarmupSeconds seconds at $Rate RPS."
    $warmupBody=(& node benchmarks/catalog-native.mjs) -join "`n"
    $warmup=$warmupBody | ConvertFrom-Json
    if(-not $warmup.file) { throw 'Warmup result was not saved.' }
    $stableSnapshots=@()
    if($Mode -eq 'microservices') {
        # Observe stable ready capacity rather than starting while a new JVM boots.
        $stable=0;$lastSignature=''
        for($attempt=0;$attempt -lt 60;$attempt++) {
            $json=kubectl --context=minikube --request-timeout=5s -n default get deployments -o json
            if($LASTEXITCODE -ne 0) { throw 'Cannot verify application readiness.' }
            $names=@('product-service','inventory-service','user-service','order-service','api-gateway')
            $apps=@(($json | ConvertFrom-Json).items | Where-Object {$_.metadata.name -in $names})
            $signature=($apps | Sort-Object {$_.metadata.name} | ForEach-Object { "$($_.metadata.name):$($_.spec.replicas):$($_.status.readyReplicas):$($_.metadata.generation)" }) -join '|'
            $allReady=$apps.Count -eq 5 -and @($apps | Where-Object { $_.status.readyReplicas -ne $_.spec.replicas }).Count -eq 0
            if($allReady -and $signature -eq $lastSignature) { $stable++ } else { $stable=0 }
            $lastSignature=$signature
            $stableSnapshots+= [pscustomobject]@{utc=[DateTime]::UtcNow.ToString('o');signature=$signature;ready=$allReady}
            if($stable -ge 3) { break }
            Start-Sleep -Seconds 5
        }
        if($stable -lt 3) { throw 'Application replica counts did not stabilize before measurement.' }
    } else {
        # Apply the same minimum 15-second stability observation to the monolith.
        for($attempt=0;$attempt -lt 4;$attempt++) {
            $probe=Invoke-RestMethod -Uri ($BaseUrl.TrimEnd('/')+'/api/v1/products/1') -TimeoutSec 10
            $payload=if($probe.data) { $probe.data } else { $probe }
            if($payload.id -ne 1) { throw 'Monolith catalog readiness contract failed.' }
            $stableSnapshots+=[pscustomobject]@{utc=[DateTime]::UtcNow.ToString('o');ready=$true}
            if($attempt -lt 3) { Start-Sleep -Seconds 5 }
        }
    }
    $env:BENCHMARK_PHASE='measurement';$env:SECONDS=[string]$Seconds
    Write-Output "Measured workload: $Mode, $Seconds seconds at $Rate RPS."
    $measuredBody=(& node benchmarks/catalog-native.mjs) -join "`n"
    $measured=$measuredBody | ConvertFrom-Json
    $metadata=[ordered]@{mode=$Mode;base=$BaseUrl;rate=$Rate;seconds=$Seconds;hotSet=$HotSet;workload=$Workload;
        warmupSeconds=$WarmupSeconds;warmupFile=$warmup.file;warmupFailed=$warmup.failed;warmupDropped=$warmup.dropped;
        measurementFile=$measured.file;readinessSnapshots=$stableSnapshots;resourceParityVerified=$false;
        requiredFailures=0;requiredGeneratorDrops=0;
        note='Caller must match total CPU/RAM, database placement/data and cache policy, and run architectures separately. Warmup and measurement are separate artifacts; elasticity is tested separately.'}
    $stamp=[DateTime]::UtcNow.ToString('yyyy-MM-ddTHH-mm-ss-fffZ')
    $file="benchmarks/results/prepared-$Mode-$stamp.json"
    $metadata | ConvertTo-Json -Depth 12 | Set-Content $file -Encoding UTF8
    Write-Output "Saved prepared workload metadata: $file"
    if(-not $measured.passed -or $measured.failed -ne 0 -or $measured.dropped -ne 0) { throw 'Measured workload failed its latency/zero-failure/zero-drop thresholds. Results are preserved.' }
} finally {
    foreach($key in $keys) { [Environment]::SetEnvironmentVariable($key,$previous[$key],'Process') }
    Pop-Location
}
