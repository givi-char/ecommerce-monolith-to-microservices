param([switch]$CorrectVmClock,[switch]$CalibrateOnly)
$ErrorActionPreference='Stop'
if($CorrectVmClock -and $CalibrateOnly){throw 'Choose clock correction or read-only calibration, not both'}
$directory=Join-Path (Split-Path $PSScriptRoot -Parent) 'benchmarks/results'
New-Item -ItemType Directory -Force $directory | Out-Null
function Read-Offset {
    $before=[DateTimeOffset]::UtcNow.ToUnixTimeMilliseconds()/1000.0
    $guest=docker exec minikube date -u '+%s.%N'
    if($LASTEXITCODE -ne 0) { throw 'Cannot read Minikube VM time.' }
    $after=[DateTimeOffset]::UtcNow.ToUnixTimeMilliseconds()/1000.0
    $seconds=[double]::Parse(($guest -join '').Trim(),[Globalization.CultureInfo]::InvariantCulture)
    return [pscustomobject]@{utc=[DateTime]::UtcNow.ToString('o');offsetSeconds=$seconds-($before+$after)/2;roundTripSeconds=$after-$before}
}
$first=Read-Offset
$report=[ordered]@{hostUtc=$first.utc;before=$first;correctionAttempted=$false;corrected=$false;calibrateOnly=[bool]$CalibrateOnly;alignmentVerified=$false;samples=@()}
if([math]::Abs($first.offsetSeconds) -gt 2 -and $CorrectVmClock) {
    $names=docker ps --format '{{.Names}}'
    if($LASTEXITCODE -ne 0) { throw 'Cannot verify running Docker workloads.' }
    $unrelated=@($names | Where-Object { $_ -notin @('minikube','ecommerce-edge','ecommerce-benchmark-direct') })
    if($unrelated.Count -gt 0) { throw 'Docker VM clock is shared with other running containers. Automatic correction was not performed.' }
    $epoch=([DateTimeOffset]::UtcNow.ToUnixTimeMilliseconds()/1000.0).ToString('F3',[Globalization.CultureInfo]::InvariantCulture)
    docker exec minikube date -u -s ("@"+$epoch)
    if($LASTEXITCODE -ne 0) { throw 'The VM clock could not be corrected; no load was started.' }
    $report.correctionAttempted=$true
    # Clear collector rate history across the wall-clock correction. The next
    # metrics configuration step persists its new template annotation in the addon.
    kubectl --context=minikube -n kube-system rollout restart deployment/metrics-server
    if($LASTEXITCODE -ne 0) { throw 'Cannot refresh resource metrics after clock correction.' }
}
for($attempt=0;$attempt -lt 4;$attempt++) {
    $sample=Read-Offset;$report.samples+= $sample
    if(((-not $CalibrateOnly) -and [math]::Abs($sample.offsetSeconds) -gt 2) -or $sample.roundTripSeconds -gt 2) {
        $report | ConvertTo-Json -Depth 8 | Set-Content (Join-Path $directory 'runtime-clock.json') -Encoding UTF8
        throw 'Clock offset/measurement uncertainty remains above two seconds; load was not started. For the local WSL host, see docs/WSL_TIME_SYNC.md before changing shared time synchronization.'
    }
    if($attempt -lt 3) { Start-Sleep -Seconds 5 }
}
$range=$report.samples|Measure-Object offsetSeconds -Minimum -Maximum
if($CalibrateOnly -and ($range.Maximum-$range.Minimum) -gt 2){
    $report|ConvertTo-Json -Depth 8|Set-Content (Join-Path $directory 'runtime-clock.json') -Encoding UTF8
    throw 'Node/host offset is not stable enough for calibration; no load was started. For the local WSL host, see docs/WSL_TIME_SYNC.md.'
}
$report.alignmentVerified=[math]::Abs($report.samples[-1].offsetSeconds) -le 2
$report | ConvertTo-Json -Depth 8 | Set-Content (Join-Path $directory 'runtime-clock.json') -Encoding UTF8
if($report.correctionAttempted) { $report.corrected=$true; $report | ConvertTo-Json -Depth 8 | Set-Content (Join-Path $directory 'runtime-clock.json') -Encoding UTF8 }
if($CalibrateOnly){Write-Output ("Read-only clock calibration: offset {0:N3}s; synchronized={1}." -f $report.samples[-1].offsetSeconds,$report.alignmentVerified)}
else{Write-Output ("Verified runtime clock: initial offset {0:N3}s, final offset {1:N3}s." -f $first.offsetSeconds,$report.samples[-1].offsetSeconds)}
