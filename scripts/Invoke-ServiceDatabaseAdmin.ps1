param([ValidateSet('inspect','prepare','provision','verify','activate','check','check-active','test','status','report')][string]$Operation='inspect',
      [switch]$PrepareCredentials)
$ErrorActionPreference='Stop'
$repository=Split-Path $PSScriptRoot -Parent
Push-Location $repository
try{
    & ./scripts/Ensure-DatabaseForward.ps1
    $body=kubectl --context=minikube -n default get secret ecommerce-secrets -o json
    if($LASTEXITCODE -ne 0){throw 'Database administration credentials unavailable'}
    $data=($body|ConvertFrom-Json).data
    $env:DIAGNOSTIC_DB_PASSWORD=[Text.Encoding]::UTF8.GetString([Convert]::FromBase64String($data.'db-password'))
    $env:DIAGNOSTIC_JDBC_URL='jdbc:mysql://127.0.0.1:13306/ecommerce?sslMode=DISABLED&allowPublicKeyRetrieval=true'
    $fields=@{}
    foreach($service in @('product','inventory','user','order')){
        $field="$service-isolated-db-password";$encoded=$data.$field
        if(-not $encoded -and $PrepareCredentials){
            $bytes=New-Object byte[] 48;$random=[Security.Cryptography.RandomNumberGenerator]::Create()
            try{$random.GetBytes($bytes)}finally{$random.Dispose()}
            $encoded=[Convert]::ToBase64String([Text.Encoding]::UTF8.GetBytes([Convert]::ToBase64String($bytes)))
        }
        if($encoded){
            $fields[$field]=$encoded
            [Environment]::SetEnvironmentVariable("SERVICE_DB_$($service.ToUpperInvariant())_PASSWORD",[Text.Encoding]::UTF8.GetString([Convert]::FromBase64String($encoded)),'Process')
        }
    }
    if($PrepareCredentials){
        @{apiVersion='v1';kind='Secret';metadata=@{name='ecommerce-secrets';namespace='default'};data=$fields}|ConvertTo-Json -Depth 5|
            kubectl --context=minikube apply --server-side --field-manager=ecommerce-isolated-databases -f -
        if($LASTEXITCODE -ne 0){throw 'Isolated database credentials could not be stored'}
    }
    $driver=Join-Path $env:USERPROFILE '.m2/repository/com/mysql/mysql-connector-j/9.7.0/mysql-connector-j-9.7.0.jar'
    java --class-path $driver scripts/ServiceDatabaseAdmin.java $Operation
    if($LASTEXITCODE -ne 0){throw "Service database operation failed: $Operation"}
}finally{
    [Environment]::SetEnvironmentVariable('DIAGNOSTIC_DB_PASSWORD',$null,'Process')
    foreach($service in @('PRODUCT','INVENTORY','USER','ORDER')){[Environment]::SetEnvironmentVariable("SERVICE_DB_${service}_PASSWORD",$null,'Process')}
    Pop-Location
}
