$ErrorActionPreference='Stop'
Push-Location (Split-Path $PSScriptRoot -Parent)
try {
    $mode=& ./scripts/Get-ScalingMode.ps1
    if($mode -eq 'Vpa'){throw 'Third-Pod timing requires Hpa or Both mode; VPA-only keeps two replicas.'}
    node benchmarks/autoscaling-timing.mjs
    $testExit=$LASTEXITCODE
    & ./scripts/Verify-Performance.ps1
    if($testExit -ne 0) { throw 'Not every third-Pod transition was verified. Inspect AUTOSCALING_TIMINGS.md.' }
} finally { Pop-Location }
