$ErrorActionPreference='Stop'
Push-Location (Split-Path $PSScriptRoot -Parent)
try {
    & ./scripts/Invoke-ServiceDatabaseAdmin.ps1 -Operation check-active
    & ./scripts/Ensure-DatabaseForward.ps1
    $encoded=kubectl --context=minikube get secret ecommerce-secrets -o jsonpath='{.data.db-password}'
    if($LASTEXITCODE -ne 0) { throw 'Database credential unavailable' }
    $env:DIAGNOSTIC_DB_PASSWORD=[Text.Encoding]::UTF8.GetString([Convert]::FromBase64String($encoded))
    $env:DIAGNOSTIC_JDBC_URL='jdbc:mysql://127.0.0.1:13306/ecommerce?sslMode=DISABLED&allowPublicKeyRetrieval=true'
    $driver=Join-Path $env:USERPROFILE '.m2/repository/com/mysql/mysql-connector-j/9.7.0/mysql-connector-j-9.7.0.jar'
    java --class-path $driver scripts/Apply-LoadSchema.java
    if($LASTEXITCODE -ne 0) { throw 'Stock operation schema creation failed' }
} finally { Remove-Item Env:DIAGNOSTIC_DB_PASSWORD -ErrorAction SilentlyContinue; Pop-Location }
