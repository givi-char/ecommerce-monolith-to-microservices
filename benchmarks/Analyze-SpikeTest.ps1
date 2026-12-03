param(
    [string]$SummaryPath,
    [string]$ReportPath = (Join-Path $PSScriptRoot 'SPIKE_RESULTS.md')
)
$ErrorActionPreference = 'Stop'
if (-not $SummaryPath) {
    $latest = Get-ChildItem (Join-Path $PSScriptRoot 'results') -Filter 'spike-native-*.json' |
        Sort-Object LastWriteTime -Descending | Select-Object -First 1
    if (-not $latest) { throw 'No completed native spike summary found.' }
    $SummaryPath = $latest.FullName
}
$summary = Get-Content -LiteralPath $SummaryPath -Raw | ConvertFrom-Json
$samples = @(Get-Content -LiteralPath $summary.timelineFile | ForEach-Object { $_ | ConvertFrom-Json } |
    Where-Object { $_.deployments })
if (-not $samples.Count) { throw 'No usable cluster snapshots found.' }
$lines = [System.Collections.Generic.List[string]]::new()
$lines.Add("# Sudden-load test: $($summary.metadata.peakUsers) virtual users")
$lines.Add('')
$lines.Add("Started (UTC): $($samples[0].utc). Finished snapshot (UTC): $($samples[-1].utc).")
$lines.Add('')
$lines.Add("Outcome: **$(if ($summary.metadata.interrupted) { 'INTERRUPTED: partial results' } elseif ($summary.passed) { 'PASSED configured error/p95 thresholds' } else { 'FAILED configured thresholds: inspect per-phase results' })**.")
$lines.Add('')
$zeroFailures=-not $summary.metadata.interrupted -and $summary.phases.baseline.failures -eq 0 -and $summary.phases.spike.failures -eq 0 -and $summary.phases.recovery.failures -eq 0
$lines.Add("Zero-failure requirement across all phases: **$(if ($zeroFailures) { 'PASSED' } else { 'NOT PASSED' })**. Error counts and latency thresholds are evaluated separately; zero failures alone does not establish the overall latency target.")
$lines.Add('')
$lines.Add("Workload: $($summary.metadata.baselineUsers) -> $($summary.metadata.peakUsers) -> $($summary.metadata.baselineUsers) simultaneous API clients; each waits $($summary.metadata.thinkMs)ms after a response. 80% product details / 20% product pages, working set $($summary.metadata.hotSet) products.")
$lines.Add('')
$lines.Add('These are virtual API users, not full browser sessions, logins, or checkout. No product, order, or inventory writes are performed. Requests/second are measured separately from the number of users.')
$lines.Add('')
$lines.Add('| Phase | Target users | Requests | Failures | Mean RPS | p50 ms | p95 ms | p99 ms | Maximum ms |')
$lines.Add('|---|---:|---:|---:|---:|---:|---:|---:|---:|')
foreach ($name in @('baseline','spike','recovery')) {
    $phase = $summary.phases.$name
    $lines.Add(('| {0} | {1} | {2} | {3} | {4:N2} | {5:N2} | {6:N2} | {7:N2} | {8:N2} |' -f
        $name, $phase.targetUsers, $phase.requests, $phase.failures, $phase.rps,
        $phase.latencyMs.p50, $phase.latencyMs.p95, $phase.latencyMs.p99, $phase.latencyMs.max))
}
$lines.Add('')
$lines.Add("Observed peak: $($summary.phases.spike.maxUsers) active users; $($summary.phases.spike.maxInFlight) simultaneous in-flight HTTP requests, including connections being established.")
$lines.Add('')
$errorRule = if ($summary.metadata.PSObject.Properties.Name -contains 'requiredFailures') { 'zero failures in each phase' } else { 'failure rate below 1% in each phase (legacy run)' }
$lines.Add("Thresholds were set before the run: $errorRule, p95 below 500ms in baseline/recovery and below 1000ms during the spike. Maximum and p99 latency remain visible even when p95 passes.")
$lines.Add('')
$lines.Add('## Kubernetes scaling timeline')
$lines.Add('')
$lines.Add('| Application | Initial desired | Maximum desired | Final ready | First scale-up s | First additional ready Pod s | Return to initial desired s | Maximum CPU / request |')
$lines.Add('|---|---:|---:|---:|---:|---:|---:|---:|')
foreach ($name in @('api-gateway','product-service','inventory-service','user-service','order-service')) {
    $states = @($samples | ForEach-Object {
        $sample = $_
        $deployment = $sample.deployments | Where-Object name -eq $name
        if ($deployment) { [PSCustomObject]@{Elapsed=$sample.elapsedSeconds; Desired=$deployment.desired; Ready=$deployment.ready} }
    })
    $initial = $states[0].Desired
    $maximum = ($states.Desired | Measure-Object -Maximum).Maximum
    $firstUp = $states | Where-Object { $_.Desired -gt $initial } | Select-Object -First 1
    $upText = if ($firstUp) { '{0:N1}' -f $firstUp.Elapsed } else { 'not increased' }
    $firstReady = $states | Where-Object { $_.Ready -gt $initial } | Select-Object -First 1
    $readyText = if ($firstReady) { '{0:N1}' -f $firstReady.Elapsed } else { 'not observed' }
    $firstDown = if ($firstUp) { $states | Where-Object { $_.Elapsed -gt $firstUp.Elapsed -and $_.Desired -eq $initial } | Select-Object -First 1 }
    $downText = if ($firstDown) { '{0:N1}' -f $firstDown.Elapsed } else { 'not observed' }
    $cpuValues = @($samples | ForEach-Object { $_.hpas | Where-Object name -eq "$name-hpa" } |
        Where-Object { $null -ne $_.cpuPercent } | Select-Object -ExpandProperty cpuPercent)
    $cpuText = if ($cpuValues.Count) { "$(( $cpuValues | Measure-Object -Maximum ).Maximum)%" } else { 'unknown' }
    $lines.Add("| $name | $initial | $maximum | $($states[-1].Ready) | $upText | $readyText | $downText | $cpuText |")
}
$lines.Add('')
$lines.Add('CPU utilization is relative to each Pod CPU request (250m), not a percentage of the whole node. For example 300% means approximately 750m CPU per Pod. HPA bounds are recorded in cluster snapshots for current runs. An application already at its configured maximum cannot scale further.')
$lines.Add('')
$lines.Add('Times are seconds from monitor start, sampled approximately every 15 seconds. A higher desired count does not mean an additional Pod is ready yet. Readiness and scale-down must be evaluated separately. Initial counts are recorded above; partially completed historical experiments are not directly comparable baselines.')
$lines.Add('')
$resourceSamples=@($samples | Where-Object { $_.phase -eq 'spike' -and $_.resources.nodeCpuStat -and $_.resources.memoryBytes })
if($resourceSamples.Count -gt 1) {
    $first=$resourceSamples[0]; $last=$resourceSamples[-1]
    $periods=[long]([regex]::Match($last.resources.nodeCpuStat,'(?m)^nr_periods (\d+)').Groups[1].Value)-[long]([regex]::Match($first.resources.nodeCpuStat,'(?m)^nr_periods (\d+)').Groups[1].Value)
    $throttled=[long]([regex]::Match($last.resources.nodeCpuStat,'(?m)^nr_throttled (\d+)').Groups[1].Value)-[long]([regex]::Match($first.resources.nodeCpuStat,'(?m)^nr_throttled (\d+)').Groups[1].Value)
    $maximumBytes=($resourceSamples | ForEach-Object { [double]$_.resources.memoryBytes } | Measure-Object -Maximum).Maximum
    $lines.Add('## Sampled node resources')
    $lines.Add('')
    $lines.Add(('Maximum sampled Minikube cgroup memory during the spike: {0:N2} GiB.' -f ($maximumBytes / 1GB)))
    if($first.resources.nodeCpuMax) { $lines.Add("Actual CPU quota/period from cpu.max: ``$($first.resources.nodeCpuMax)`` microseconds (quota divided by period is the allowed core count).") }
    if($periods -gt 0) { $lines.Add(('CPU throttling occurred in {0:N2}% of {1} quota accounting periods between the first and last spike resource samples. This is a fraction of periods, not a percentage of wall-clock stall time.' -f (100.0*$throttled/$periods),$periods)) }
    $lines.Add('Node PSI and VM PSI are separate fields in the raw snapshots; missing/failed diagnostic samples do not count as zero pressure. These snapshots are sampled observations, not a guarantee that every brief resource peak was captured.')
    $lines.Add('')
}
$from = ([DateTimeOffset]$samples[0].utc).ToUnixTimeMilliseconds()
$to = ([DateTimeOffset]$samples[-1].utc).ToUnixTimeMilliseconds()
$lines.Add("[Grafana for this test window](http://127.0.0.1:3000/d/ecommerce-performance/ecommerce-performance?from=$from&to=$to)")
$lines.Add('')
$lines.Add("Raw summary: $([System.IO.Path]::GetFileName($SummaryPath)). Cluster samples: $([System.IO.Path]::GetFileName($summary.timelineFile)). Files are retained locally under benchmarks/results/.")
$lines.Add('')
$lines.Add("Entry URL: $($summary.metadata.base). This test does not establish superiority over a monolith. A comparison needs the same generator, workload, resource budget and network path for both architectures.")
Set-Content -LiteralPath $ReportPath -Value ($lines -join "`n") -Encoding UTF8
Write-Output "Saved spike report: $ReportPath"
