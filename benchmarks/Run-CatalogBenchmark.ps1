param(
    [ValidateSet('monolith','microservices')] [string]$Mode = 'microservices',
    [string]$BaseUrl = 'http://host.docker.internal:8090',
    [ValidateRange(1,10000)] [int]$Rate = 30,
    [string]$Duration = '60s',
    [ValidateSet('steady','spike','soak')] [string]$Profile = 'steady',
    [ValidateSet('detail','list','catalog')] [string]$Workload = 'catalog',
    [ValidateRange(1,15000)] [int]$HotSet = 100,
    [string]$RunName = 'manual',
    [string]$Network = ''
)
$ErrorActionPreference = 'Stop'
$resultDirectory = Join-Path $PSScriptRoot 'results'
New-Item -ItemType Directory -Path $resultDirectory -Force | Out-Null
$stamp = Get-Date -Format 'yyyyMMdd-HHmmss'
$resultName = "$Mode-$Workload-$stamp.json"
$networkArguments = @('--add-host', 'host.docker.internal:host-gateway')
if ($Network) { $networkArguments = @('--network', $Network) }
docker run --rm `
    @networkArguments `
    --mount "type=bind,source=$PSScriptRoot,target=/scripts,readonly" `
    --mount "type=bind,source=$resultDirectory,target=/results" `
    -e "BASE_URL=$BaseUrl" -e "MODE=$Mode" -e "RATE=$Rate" -e "DURATION=$Duration" `
    -e "PROFILE=$Profile" -e "WORKLOAD=$Workload" -e "HOT_SET=$HotSet" -e "RUN_NAME=$RunName" `
    -e "SUMMARY_FILE=/results/$resultName" grafana/k6:2.4.0 run /scripts/catalog.js
if ($LASTEXITCODE -ne 0) { throw "Benchmark failed its checks/thresholds. Inspect $resultDirectory/$resultName" }
$summary = Get-Content (Join-Path $resultDirectory $resultName) -Raw | ConvertFrom-Json
if ($summary.metrics.http_req_duration.values.min -lt 0) { throw 'Invalid timings: VM clock changed. Stabilize Docker/host clock and repeat this run.' }
Write-Output "Saved benchmark: $resultDirectory/$resultName"
