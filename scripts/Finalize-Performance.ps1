param([switch]$SkipServiceSuite,[switch]$BuildChanged,
      [string[]]$BuildServices=@('product-service','api-gateway'),
      [switch]$ServiceSuiteOnly, [switch]$Diagnostics,
      [ValidateRange(0,64)][int]$NodeCpus=0, [switch]$SmokeOnly, [switch]$FailoverOnly,
      [switch]$AutoscalingOnly, [switch]$DeployOnly, [switch]$AutoscalingTestOnly,
      [switch]$PreparedBenchmarkSmokeOnly, [switch]$ClockOnly, [string]$BuildServicesCsv='', [switch]$FunctionalOnly,
      [switch]$ComposeDatabaseOnly, [switch]$BackupOnly, [switch]$RegistrationOnly, [switch]$VerticalAutoscalingOnly, [switch]$VerticalVerificationOnly,
      [switch]$BuildOnly)
$ErrorActionPreference='Stop'
. "$PSScriptRoot/Invoke-CheckedNative.ps1"
$repository=Split-Path $PSScriptRoot -Parent
function Get-ServiceInputFingerprint([string]$Service) {
    $files=@(Get-ChildItem "services/$Service/src" -Recurse -File)+@(Get-Item "services/$Service/pom.xml",'scripts/Dockerfile.runtime')
    $lines=$files | Sort-Object FullName | ForEach-Object { $_.FullName+':'+(Get-FileHash -LiteralPath $_.FullName -Algorithm SHA256).Hash }
    $hash=[Security.Cryptography.SHA256]::Create()
    try { return ([BitConverter]::ToString($hash.ComputeHash([Text.Encoding]::UTF8.GetBytes(($lines -join "`n"))))).Replace('-','').ToLowerInvariant() }
    finally { $hash.Dispose() }
}
Push-Location $repository
try {
    if($VerticalVerificationOnly) {
        $mode=& ./scripts/Get-ScalingMode.ps1
        if($mode -eq 'Hpa'){throw 'Enable Vpa or Both mode before automatic memory verification'}
        kubectl --context=minikube -n default apply -f k8s/application-disruption-budgets.yaml
        if($LASTEXITCODE -ne 0){throw 'Autoscaling availability policy update failed'}
        & ./scripts/Verify-VerticalAutoscaling.ps1 -Mode $mode; & ./scripts/Verify-Performance.ps1; return
    }
    if($VerticalAutoscalingOnly) { & ./scripts/Install-VerticalAutoscaling.ps1; & ./scripts/Verify-VerticalAutoscaling.ps1 -Mode Both; & ./scripts/Verify-Performance.ps1; return }
    if($RegistrationOnly) { & ./benchmarks/Run-FunctionalVerification.ps1 -RegistrationOnly; return }
    if($BackupOnly) { & ./scripts/Backup-LocalDatabase.ps1; return }
    if($ComposeDatabaseOnly) { & ./scripts/Initialize-ComposeDatabase.ps1; docker compose config --quiet; if($LASTEXITCODE -ne 0){throw 'Compose validation failed'}; return }
    if($FunctionalOnly) { & ./benchmarks/Run-FunctionalVerification.ps1; return }
    if($ClockOnly) { & ./scripts/Sync-PerformanceClock.ps1; & ./scripts/Configure-AutoscalingMetrics.ps1; return }
    if($SmokeOnly) { & ./scripts/Verify-Performance.ps1; return }
    if($FailoverOnly) { & ./benchmarks/Run-Failover.ps1; return }
    if($AutoscalingTestOnly) { & ./benchmarks/Run-AutoscalingTest.ps1; return }
    if($PreparedBenchmarkSmokeOnly) { & ./benchmarks/Run-PreparedCatalog.ps1 -Rate 1 -Seconds 1 -WarmupSeconds 1 -HotSet 1 -Workload detail; return }
    if($AutoscalingOnly) { & ./scripts/Apply-AutoscalingPolicy.ps1; & ./scripts/Verify-Performance.ps1; return }
    if($NodeCpus -gt 0) { & ./scripts/Set-LocalNodeCpu.ps1 -Cpus $NodeCpus }
    if($BuildChanged) {
        $verifiedInputs=@{}
        if($BuildServicesCsv) { $BuildServices=$BuildServicesCsv.Split(',') }
        $env:MAVEN_OPTS='-Xmx256m'
        foreach($service in $BuildServices) {
            if($service -notin @('product-service','inventory-service','user-service','order-service','api-gateway')) {
                throw "Unsupported application: $service"
            }
            $verifiedInputs[$service]=Get-ServiceInputFingerprint $service
            Invoke-CheckedNative -Executable ./mvnw.cmd -Arguments @('-B','-ntp','-o','-f',"services/$service/pom.xml",'-DargLine=-Xmx384m','clean','verify') -FailureMessage "Verification failed: $service"
            if($service -eq 'order-service') { & ./scripts/Verify-CheckoutMySql.ps1 }
            if((Get-ServiceInputFingerprint $service) -ne $verifiedInputs[$service]) { throw "Source changed during verification: $service. Rebuild before deployment." }
            $image=[regex]::Match((Get-Content "k8s/$service.yaml" -Raw),'image:\s+(ecommerce-[^\s]+)').Groups[1].Value
            Invoke-CheckedNative -Executable docker -Arguments @('build','-f','scripts/Dockerfile.runtime','--build-arg',"JAR_FILE=target/$service-0.0.1-SNAPSHOT.jar",'-t',$image,"services/$service") -FailureMessage "Image build failed: $service"
            Invoke-CheckedNative -Executable minikube -Arguments @('image','load',$image) -FailureMessage "Image load failed: $service"
        }
        foreach($service in $BuildServices) {
            if((Get-ServiceInputFingerprint $service) -ne $verifiedInputs[$service]) { throw "Source changed during image packaging: $service. Rebuild before deployment." }
        }
    }
    if($BuildOnly){if(-not $BuildChanged){throw 'BuildOnly requires BuildChanged'};Write-Output 'Requested images verified, built and loaded; deployments were not changed.';return}
    $selectedScalingMode=& ./scripts/Get-ScalingMode.ps1
    & ./scripts/Ensure-InternalServiceKey.ps1
    & ./scripts/Apply-LoadSchema.ps1
    & ./scripts/Ensure-ServiceDatabaseUsers.ps1
    kubectl --context=minikube apply -f k8s/redis.yaml
    if($LASTEXITCODE -ne 0){throw 'Redis configuration update failed'}
    kubectl --context=minikube rollout status deployment/redis --timeout=180s
    if($LASTEXITCODE -ne 0){throw 'Redis rollout failed'}
    kubectl --context=minikube apply -f k8s/mysql.yaml
    if($LASTEXITCODE -ne 0){throw 'MySQL configuration update failed'}
    kubectl --context=minikube rollout status statefulset/mysql --timeout=300s
    if($LASTEXITCODE -ne 0){throw 'MySQL rollout failed'}
    Invoke-CheckedNative -Executable docker -Arguments @('compose','-f','edge/compose.yaml','up','-d','--force-recreate') -FailureMessage 'Ingress update failed'
    & ./scripts/Configure-AutoscalingMetrics.ps1
    & ./scripts/Configure-FastHpaController.ps1
    # Only this repository and the named local cluster are operated on.
    foreach($service in @('user-service','order-service','inventory-service','product-service','api-gateway')) {
        if($BuildChanged -and $verifiedInputs.ContainsKey($service) -and (Get-ServiceInputFingerprint $service) -ne $verifiedInputs[$service]) {
            throw "Source changed before rollout: $service. Rebuild before deployment."
        }
        kubectl --context=minikube -n default apply -f "k8s/$service.yaml"
        if($LASTEXITCODE -ne 0) { throw "Deployment failed: $service" }
        kubectl --context=minikube -n default rollout status "deployment/$service" --timeout=300s
        if($LASTEXITCODE -ne 0) { throw "Rollout failed: $service" }
    }
    & ./scripts/Set-ScalingMode.ps1 -Mode $selectedScalingMode
    kubectl --context=minikube apply -f k8s/application-disruption-budgets.yaml
    if($LASTEXITCODE -ne 0) { throw 'Application disruption budget deployment failed' }
    if($DeployOnly) { & ./scripts/Verify-Performance.ps1; return }
    $suiteStartedUtc=[DateTime]::UtcNow
    if(-not $SkipServiceSuite) {
        try { & ./benchmarks/Run-ServiceSuite.ps1 -Diagnostics:$Diagnostics }
        catch { Write-Warning "Service suite did not pass; retaining failure and continuing independent spike diagnostics. $_" }
    }
    $suiteFile=Get-ChildItem benchmarks/results -Filter 'services-*.json' | Where-Object {$_.Name -notlike '*-diagnostics.json'} | Sort-Object LastWriteTime -Descending | Select-Object -First 1
    if(-not $suiteFile) { throw 'No service suite result exists' }
    if(-not $SkipServiceSuite -and $suiteFile.LastWriteTimeUtc -lt $suiteStartedUtc){throw 'This invocation produced no new service suite result; an older result cannot verify this run.'}
    $suite=Get-Content $suiteFile.FullName -Raw | ConvertFrom-Json
    & ./benchmarks/Analyze-ServiceSuite.ps1 -SummaryPath $suiteFile.FullName
    $suitePassed=$suite.completed -eq $true -and $suite.fixtureCleanupCompleted -eq $true -and $suite.results.Count -eq 12 -and @($suite.results | Where-Object {-not $_.passed}).Count -eq 0 -and $suite.consistency.passed
    if(-not $suitePassed) { Write-Warning 'Independent service suite failed its original thresholds. This run cannot produce final successful verification.' }
    if($ServiceSuiteOnly) {
        if(-not $suitePassed) { throw 'Independent service suite failed its original thresholds.' }
        Write-Output 'Independent service suite passed; no spike or final verification was requested in this invocation.'
        return
    }
    if($selectedScalingMode -eq 'Vpa'){throw 'HPA spike verification requires Hpa or Both mode; the independent service results remain available.'}
    $policyBody=kubectl --context=minikube -n default get hpa -o json
    if($LASTEXITCODE -ne 0) { throw 'Cannot inspect HPA baseline policy' }
    $baselinePolicy=($policyBody | ConvertFrom-Json).items
    Write-Output 'Waiting for catalog/gateway to reach their configured idle baseline before independent spike measurement.'
    $idle=$false
    for($attempt=0;$attempt -lt 30;$attempt++) {
        $body=kubectl --context=minikube -n default get deployments product-service api-gateway -o json
        if($LASTEXITCODE -ne 0) { throw 'Cannot inspect idle baseline' }
        $apps=($body | ConvertFrom-Json).items
        $notIdle=@($apps | Where-Object {
            $deployment=$_
            $minimum=($baselinePolicy | Where-Object {$_.spec.scaleTargetRef.name -eq $deployment.metadata.name}).spec.minReplicas
            $deployment.spec.replicas -ne $minimum -or $deployment.status.readyReplicas -ne $minimum
        })
        if($notIdle.Count -eq 0) { $idle=$true;break }
        Start-Sleep -Seconds 3
    }
    if(-not $idle) { throw 'Catalog/gateway did not reach their configured ready HPA minima.' }
    $spikeStart=[DateTime]::UtcNow
    $env:BASE_URL='http://127.0.0.1:8090'
    $env:BASELINE_USERS='10';$env:PEAK_USERS='1000'
    $env:BASELINE_SECONDS='30';$env:SPIKE_SECONDS='120';$env:RECOVERY_SECONDS='360'
    $env:THINK_MS='1000';$env:HOT_SET='15000'
    Write-Output 'Starting full 10 -> 1000 -> 10 user test, including six-minute recovery.'
    node benchmarks/spike-users-native.mjs *> benchmarks/results/final-spike.log
    $spikeExit=$LASTEXITCODE
    $spikeFile=Get-ChildItem benchmarks/results -Filter 'spike-native-*.json' | Sort-Object LastWriteTime -Descending | Select-Object -First 1
    if(-not $spikeFile -or $spikeFile.LastWriteTimeUtc -lt $spikeStart) { throw 'Spike run did not produce a current result' }
    & ./benchmarks/Analyze-SpikeTest.ps1 -SummaryPath $spikeFile.FullName
    $spike=Get-Content $spikeFile.FullName -Raw | ConvertFrom-Json
    & ./scripts/Verify-Performance.ps1
    if($spikeExit -ne 0 -or -not $spike.passed) { throw 'Spike test failed its original zero-failure/latency thresholds; inspect final-spike.log and SPIKE_RESULTS.md.' }
    if(-not $suitePassed) { throw 'Spike diagnostics completed, but independent service suite remains failing; final verification is not passed.' }
    $reports=@(Get-ChildItem 'services/*/target/surefire-reports/TEST-*.xml')
    $tests=0;$failures=0
    foreach($file in $reports) {
        [xml]$report=Get-Content $file.FullName
        $tests += [int]$report.testsuite.tests
        $failures += [int]$report.testsuite.failures + [int]$report.testsuite.errors
    }
    if($tests -eq 0 -or $failures -gt 0) { throw 'Regression test reports are missing or failing' }
    @(
        '# Final performance verification', '',
        "Completed (UTC): $([DateTime]::UtcNow.ToString('o')).", '',
        "Regression tests: $tests passed, zero failures/errors.",
        "Independent workloads: $($suite.results.Count) stages, $((($suite.results | Measure-Object requests -Sum).Sum)) requests, zero failures and generator drops; p95 below 1000ms in each stage.",
        "Stock consistency: $($suite.consistency.stock) remaining; $($suite.consistency.orders) fixture orders. All fault injection checks passed.",
        "Full 1000-user spike: passed zero-failure thresholds and the six-minute recovery phase.", '',
        '[Independent service results](SERVICE_RESULTS.md) | [Spike and scaling results](SPIKE_RESULTS.md)', '',
        "Raw sources: $($suiteFile.Name), $($spikeFile.Name).", '',
        'Local single-node API workloads only. This does not establish unlimited capacity or a resource-matched monolith comparison.'
    ) | Set-Content benchmarks/FINAL_VERIFICATION.md -Encoding UTF8
    Write-Output 'Final service, spike and smoke verification passed.'
} finally { Pop-Location }
