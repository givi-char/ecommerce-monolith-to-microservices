$ErrorActionPreference='Stop'
$mode=& "$PSScriptRoot/Get-ScalingMode.ps1"
& "$PSScriptRoot/Set-ScalingMode.ps1" -Mode $mode