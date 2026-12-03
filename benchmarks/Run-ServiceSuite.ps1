param([string]$Rates = '100,300', [int]$Seconds = 30, [string]$Workloads = '', [switch]$Diagnostics,[switch]$CalibrateClockOffset,
      [ValidateRange(1,600)][int]$WriteSeconds = 30, [switch]$WriteViaGateway)
$ErrorActionPreference = 'Stop'
function Invoke-SuiteDocker([string[]]$DockerArguments) {
    # Windows PowerShell turns redirected native stderr into ErrorRecords.
    # Compose progress is stderr even on success; check its actual exit code.
    $previous=$ErrorActionPreference
    try {
        $ErrorActionPreference='Continue'
        & docker @DockerArguments 2>&1 | ForEach-Object { $_.ToString() }
        $dockerExit=$LASTEXITCODE
    } finally { $ErrorActionPreference=$previous }
    if($dockerExit -ne 0){throw "Benchmark Docker command failed (exit $dockerExit)"}
}
Push-Location (Split-Path $PSScriptRoot -Parent)
try {
    # Correlation with Kubernetes/Prometheus is invalid after VM clock drift.
    # Verification is read-only; correction remains an explicit guarded action.
    & ./scripts/Sync-PerformanceClock.ps1 -CalibrateOnly:$CalibrateClockOffset
    if($env:SUITE_AUTOSCALE_PROBE -eq '1' -and (Test-Path -LiteralPath 'benchmarks/results/stop-autoscaling-test')) {
        throw 'Autoscaling test stopped at the workload boundary; no new fixture or load was started.'
    }
    & ./scripts/Ensure-DatabaseForward.ps1
    kubectl --context=minikube apply -f benchmarks/direct-services.yaml
    if ($LASTEXITCODE -ne 0) { throw 'Benchmark service creation failed' }
    Invoke-SuiteDocker -DockerArguments @('compose','-f','benchmarks/compose.yaml','up','-d')
    $encoded = kubectl --context=minikube get secret ecommerce-secrets -o jsonpath='{.data.db-password}'
    if ($LASTEXITCODE -ne 0) { throw 'Database credential unavailable' }
    $env:DIAGNOSTIC_DB_PASSWORD = [Text.Encoding]::UTF8.GetString([Convert]::FromBase64String($encoded))
    $internalEncoded=kubectl --context=minikube get secret ecommerce-secrets -o jsonpath='{.data.internal-service-key}'
    if($LASTEXITCODE -ne 0 -or -not $internalEncoded){throw 'Internal benchmark authentication unavailable'}
    $env:SUITE_INTERNAL_SERVICE_KEY=[Text.Encoding]::UTF8.GetString([Convert]::FromBase64String($internalEncoded))
    $env:DIAGNOSTIC_JDBC_URL = 'jdbc:mysql://127.0.0.1:13306/ecommerce?sslMode=DISABLED&allowPublicKeyRetrieval=true'
    $env:DIAGNOSTIC_JDBC_JAR = Join-Path $env:USERPROFILE '.m2/repository/com/mysql/mysql-connector-j/9.7.0/mysql-connector-j-9.7.0.jar'
    $env:SUITE_RATES = $Rates
    $env:SUITE_SECONDS = $Seconds
    $env:SUITE_WORKLOADS = $Workloads
    $env:SUITE_WRITE_SECONDS = "$WriteSeconds"
    $env:SUITE_WRITE_VIA_GATEWAY = if($WriteViaGateway){'1'}else{'0'}
    $env:SUITE_DIAGNOSTICS = if($Diagnostics) { '1' } else { '0' }
    node benchmarks/service-suite.mjs
    if ($LASTEXITCODE -ne 0) { throw 'Service suite failed; inspect the saved JSON and fixture cleanup output.' }
} finally {
    Remove-Item Env:DIAGNOSTIC_DB_PASSWORD -ErrorAction SilentlyContinue
    Remove-Item Env:SUITE_INTERNAL_SERVICE_KEY -ErrorAction SilentlyContinue
    try { Invoke-SuiteDocker -DockerArguments @('compose','-f','benchmarks/compose.yaml','down') }
    finally {
        try { kubectl --context=minikube delete -f benchmarks/direct-services.yaml --ignore-not-found }
        finally { Pop-Location }
    }
}
