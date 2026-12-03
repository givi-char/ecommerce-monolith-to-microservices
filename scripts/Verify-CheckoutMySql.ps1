$ErrorActionPreference='Stop'
. "$PSScriptRoot/Invoke-CheckedNative.ps1"
& "$PSScriptRoot/Ensure-DatabaseForward.ps1"
$encoded=kubectl --context=minikube get secret ecommerce-secrets -o jsonpath='{.data.db-password}'
if($LASTEXITCODE -ne 0 -or -not $encoded){throw 'Local checkout test credential unavailable'}
try {
    $env:CHECKOUT_MYSQL_URL='jdbc:mysql://127.0.0.1:13306/'
    $env:CHECKOUT_MYSQL_PASSWORD=[Text.Encoding]::UTF8.GetString([Convert]::FromBase64String($encoded))
    Invoke-CheckedNative -Executable "$PSScriptRoot/../mvnw.cmd" -Arguments @('-B','-ntp','-o','-f',"$PSScriptRoot/../services/order-service/pom.xml",'-Dtest=CheckoutMySqlConcurrencyTests','-DargLine=-Xmx256m','test') -FailureMessage 'Real MySQL checkout concurrency verification failed'
} finally {Remove-Item Env:CHECKOUT_MYSQL_URL,Env:CHECKOUT_MYSQL_PASSWORD -ErrorAction SilentlyContinue}
