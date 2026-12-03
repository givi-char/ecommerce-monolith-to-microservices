param([string]$SummaryPath)
$ErrorActionPreference = 'Stop'
if (-not $SummaryPath) {
    $SummaryPath = (Get-ChildItem "$PSScriptRoot/results/services-*.json" | Where-Object {$_.Name -notlike '*-diagnostics.json'} | Sort-Object LastWriteTime -Descending | Select-Object -First 1).FullName
}
$data = Get-Content -LiteralPath $SummaryPath -Raw | ConvertFrom-Json
$lines = [System.Collections.Generic.List[string]]::new()
$lines.Add('# Independent service load verification')
$lines.Add('')
$lines.Add("Source: ``$([IO.Path]::GetFileName($SummaryPath))``. Start: $($data.startedUtc).")
$lines.Add('')
if($data.environmentInterruption){
    $lines.Add('Timing interrupted: generator/clock continuity failed. This incomplete run is not a valid capacity measurement. Earlier observations remain recorded below.')
    $lines.Add(($data.environmentInterruption|ConvertTo-Json -Compress))
    $lines.Add('')
}elseif($data.completed -ne $true){
    $lines.Add('INCOMPLETE: the full workload and final consistency checks did not complete. Do not report this as a successful suite.')
    $lines.Add('')
}
$lines.Add("Fixture cleanup completed: $($data.fixtureCleanupCompleted -eq $true).")
$lines.Add('')
$stamp=[IO.Path]::GetFileNameWithoutExtension($SummaryPath) -replace '^services-',''
$diagnosticFiles=@(Get-ChildItem (Split-Path $SummaryPath -Parent) -Filter "$stamp-*-threads.log")
if($data.diagnosticsEnabled -or $diagnosticFiles.Count -gt 0) {
    $lines.Add('Diagnostic run: user-profile stages requested JVM thread dumps during timed measurements. These operations can perturb latency. Preserve these observations for diagnosis; use a separate run without diagnostics for final performance assessment.')
    $lines.Add('')
}
$lines.Add('Each workload runs sequentially against its own Kubernetes Service and available replicas, through a temporary localhost HAProxy/NodePort route. Gateway tests use the application ingress. These are deployment results, not single-pod capacity guarantees. Login is password verification plus refresh-token storage; checkout includes current-price lookup, stock reduction and order persistence.')
if($data.writesViaGateway){
    $lines.Add('Login and checkout in this run use the public HAProxy -> API gateway -> backend route, rather than the direct service benchmark ports. Read workloads retain their separately addressed Service routes.')
}
$lines.Add('')
$lines.Add('| Workload | Target RPS | Duration s | Requests | Failed | Generator drops | Successful RPS | p95 ms | p99 ms | 0 errors/drops and p95 < 1s |')
$lines.Add('|---|---:|---:|---:|---:|---:|---:|---:|---:|---|')
foreach ($r in $data.results) {
    $lines.Add(('| {0} | {1} | {2} | {3} | {4} | {5} | {6:N2} | {7:N2} | {8:N2} | {9} |' -f $r.name,$r.targetRps,$r.seconds,$r.requests,$r.failed,$r.dropped,$r.successfulRps,$r.latencyMs.p95,$r.latencyMs.p99,$r.passed))
}
$lines.Add('')
if($null -eq $data.consistency) {
    $lines.Add('Stock/order consistency: **NOT VERIFIED**. The final consistency probe did not complete; successful preparatory fault checks do not establish checkout consistency for this run.')
} else {
    $lines.Add("Stock/order consistency: $($data.consistency | ConvertTo-Json -Compress).")
}
$lines.Add('')
$lines.Add("Fault injection checks: $($data.faultChecks | ConvertTo-Json -Compress).")
$lines.Add('')
$lines.Add('Only marked, isolated fixture products/users are created. Inventory writes and orders use the fixture product; cleanup verifies markers and deletes only the matching records. The workload has a single stock row and one seeded order history. Broader datasets, long-duration soak tests and multi-node failures require separate verification. No claim of unlimited traffic, zero failures outside measured conditions, or superiority over a resource-matched monolith is established by this suite.')
Set-Content -LiteralPath "$PSScriptRoot/SERVICE_RESULTS.md" -Value $lines -Encoding UTF8
Write-Output "$PSScriptRoot/SERVICE_RESULTS.md"
