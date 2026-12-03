$ErrorActionPreference='Stop'
& "$PSScriptRoot/Invoke-ServiceDatabaseAdmin.ps1" -Operation check-active
& "$PSScriptRoot/Invoke-ServiceDatabaseAdmin.ps1" -Operation provision
& "$PSScriptRoot/Invoke-ServiceDatabaseAdmin.ps1" -Operation verify
