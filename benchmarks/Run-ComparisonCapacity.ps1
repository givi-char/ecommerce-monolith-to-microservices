param(
    [ValidateSet('microservices','monolith')][string]$Mode='microservices',
    [string]$BaseUrl='',
    [string]$Profiles='spike,ramp,waves,memory-pages,sustained-mix'
)
$ErrorActionPreference='Stop'
. "$PSScriptRoot/../scripts/Invoke-CheckedNative.ps1"
Push-Location (Split-Path $PSScriptRoot -Parent)
$keys=@('MODE','BASE_URL','CAPACITY_PROFILES','OBSERVE_KUBERNETES')
$previous=@{}
foreach($key in $keys){$previous[$key]=[Environment]::GetEnvironmentVariable($key,'Process')}
$awake=$false
$loadError=$null;$resourceError=$null
try {
    if(-not $BaseUrl){$BaseUrl=if($Mode -eq 'monolith'){'http://127.0.0.1:8080'}else{'http://127.0.0.1:8090'}}
    if($Mode -eq 'microservices'){
        & ./scripts/Verify-ScalingMode.ps1
        if((& ./scripts/Get-ScalingMode.ps1) -ne 'Hpa'){throw 'Keep VPA Off and select Hpa mode before this fixed-memory test'}
        & ./scripts/Sync-PerformanceClock.ps1
    }
    $env:MODE=$Mode;$env:BASE_URL=$BaseUrl;$env:CAPACITY_PROFILES=$Profiles
    $env:OBSERVE_KUBERNETES=if($Mode -eq 'microservices'){'1'}else{'0'}
    if(-not ('CapacityAwake' -as [type])){
        Add-Type -TypeDefinition 'using System; using System.Runtime.InteropServices; public static class CapacityAwake { [DllImport("kernel32.dll")] public static extern uint SetThreadExecutionState(uint flags); }'
    }
    [CapacityAwake]::SetThreadExecutionState(2147483649)|Out-Null;$awake=$true
    $before=@(Get-ChildItem benchmarks/results -Filter "capacity-$Mode-*.json"|Select-Object -ExpandProperty Name)
    try {Invoke-CheckedNative -Executable node -Arguments @('benchmarks/comparison-capacity.mjs')}
    catch {$loadError=$_;Write-Output ('Capacity profiles did not all pass: '+$_.Exception.Message)}
    $new=@(Get-ChildItem benchmarks/results -Filter "capacity-$Mode-*.json"|Where-Object {$_.Name -notin $before -and $_.Name -notlike '*-resources.json'})
    if($new.Count -ne 1){throw 'Cannot identify this run unambiguously'}
    $capacityResult=Get-Content -LiteralPath $new[0].FullName -Raw | ConvertFrom-Json
    if($Mode -eq 'microservices'){
        $safeForCollection=$capacityResult.preflight.passed -and
            -not $capacityResult.environmentInterruption -and @($capacityResult.results).Count -gt 0
        if($safeForCollection){
            try {Invoke-CheckedNative -Executable node -Arguments @('benchmarks/collect-capacity-resources.mjs',$new[0].FullName)}
            catch {$resourceError=$_;Write-Output ('Resource verification incomplete: '+$_.Exception.Message)}
            if($capacityResult.completed -and -not $capacityResult.environmentInterruption){
                & ./scripts/Verify-Performance.ps1
            }else{Write-Output 'Skipped post-run smoke checks because the capacity run did not complete.'}
        }else{Write-Output 'Skipped post-run collection and smoke checks because load did not safely complete.'}
    }
    Write-Output "Capacity evidence: $($new[0].FullName)"
    if($loadError){throw $loadError}
    if($resourceError){throw $resourceError}
} finally {
    if($awake){[CapacityAwake]::SetThreadExecutionState(2147483648)|Out-Null}
    foreach($key in $keys){[Environment]::SetEnvironmentVariable($key,$previous[$key],'Process')}
    Pop-Location
}
