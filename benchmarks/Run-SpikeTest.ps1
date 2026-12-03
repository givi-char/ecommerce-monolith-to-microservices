param(
    [ValidateRange(1,2000)] [int]$PeakUsers = 200,
    [ValidateRange(1,500)] [int]$BaselineUsers = 10,
    [ValidateRange(5,300)] [int]$BaselineSeconds = 30,
    [ValidateRange(10,600)] [int]$SpikeSeconds = 120,
    [ValidateRange(10,900)] [int]$RecoverySeconds = 360,
    [ValidateRange(1,15000)] [int]$HotSet = 15000,
    [string]$BaseUrl = ''
)
$ErrorActionPreference = 'Stop'
if ($PeakUsers -lt $BaselineUsers) { throw 'PeakUsers must be at least BaselineUsers.' }
$resultDirectory = Join-Path $PSScriptRoot 'results'
New-Item -ItemType Directory -Path $resultDirectory -Force | Out-Null
$stamp = Get-Date -Format 'yyyyMMdd-HHmmss'
$summaryName = "spike-users-$stamp.json"
$snapshots = Join-Path $resultDirectory "spike-users-$stamp-cluster.jsonl"
$events = Join-Path $resultDirectory "spike-users-$stamp-events.json"
if (-not $BaseUrl) {
    $gatewayIp = kubectl --context=minikube get service api-gateway -o jsonpath='{.spec.clusterIP}'
    if ($LASTEXITCODE -ne 0) { throw 'Minikube gateway unavailable.' }
    $BaseUrl = "http://${gatewayIp}:8090"
} else {
    $parsedBase = $null
    if (-not [Uri]::TryCreate($BaseUrl,[UriKind]::Absolute,[ref]$parsedBase) -or
        $parsedBase.Scheme -ne 'http' -or $parsedBase.UserInfo -or $parsedBase.Query -or $parsedBase.Fragment -or $parsedBase.AbsolutePath -ne '/') {
        throw 'BaseUrl must be an absolute HTTP origin without credentials, path, query, or fragment.'
    }
    $BaseUrl = $parsedBase.GetLeftPart([UriPartial]::Authority)
}
$monitor = Start-Job -ArgumentList $snapshots -ScriptBlock {
    param($outputFile)
    $watch = [System.Diagnostics.Stopwatch]::StartNew()
    while ($true) {
        try {
            $deployments = kubectl --context=minikube get deployments -o json --request-timeout=5s | ConvertFrom-Json
            $hpas = kubectl --context=minikube get hpa -o json --request-timeout=5s | ConvertFrom-Json
            $sample = [ordered]@{
                utc = [DateTime]::UtcNow.ToString('o')
                elapsedSeconds = [math]::Round($watch.Elapsed.TotalSeconds, 2)
                deployments = @($deployments.items | ForEach-Object {
                    @{ name=$_.metadata.name; desired=$_.spec.replicas; ready=$_.status.readyReplicas }
                })
                hpas = @($hpas.items | ForEach-Object {
                    @{ name=$_.metadata.name; current=$_.status.currentReplicas; desired=$_.status.desiredReplicas;
                        cpuPercent=$_.status.currentMetrics[0].resource.current.averageUtilization }
                })
            }
            $sample | ConvertTo-Json -Depth 8 -Compress | Add-Content -LiteralPath $outputFile
        } catch {
            @{utc=[DateTime]::UtcNow.ToString('o'); error=$_.Exception.Message} |
                ConvertTo-Json -Compress | Add-Content -LiteralPath $outputFile
        }
        Start-Sleep -Seconds 15
    }
}
try {
    docker run --rm --network container:minikube `
        --mount "type=bind,source=$PSScriptRoot,target=/scripts,readonly" `
        --mount "type=bind,source=$resultDirectory,target=/results" `
        -e "BASE_URL=$BaseUrl" -e "BASELINE_USERS=$BaselineUsers" -e "PEAK_USERS=$PeakUsers" `
        -e "BASELINE_SECONDS=$BaselineSeconds" -e "SPIKE_SECONDS=$SpikeSeconds" -e "RECOVERY_SECONDS=$RecoverySeconds" `
        -e "HOT_SET=$HotSet" -e "RUN_NAME=spike-$stamp" -e "SUMMARY_FILE=/results/$summaryName" `
        grafana/k6:2.4.0 run /scripts/spike-users.js
    $testExit = $LASTEXITCODE
} finally {
    Stop-Job $monitor
    Receive-Job $monitor -ErrorAction Continue | Out-Default
    Remove-Job $monitor
    kubectl --context=minikube get events --field-selector reason=SuccessfulRescale -o json |
        Set-Content -LiteralPath $events
}
Write-Output "Target: $BaseUrl"
Write-Output "Summary: $(Join-Path $resultDirectory $summaryName)"
Write-Output "Cluster timeline: $snapshots"
$summary = Get-Content (Join-Path $resultDirectory $summaryName) -Raw | ConvertFrom-Json
if (-not $summary.metadata.timingValid) { throw 'Invalid timing samples; do not use this run for latency conclusions.' }
if ($testExit -ne 0) { throw 'Spike test was interrupted or exceeded its error/latency thresholds; inspect the recorded results.' }
