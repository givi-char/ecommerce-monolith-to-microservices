$ErrorActionPreference='Stop'
$encoded=kubectl --context=minikube -n default get secret ecommerce-secrets -o jsonpath='{.data.internal-service-key}'
if($LASTEXITCODE -ne 0){throw 'Existing ecommerce-secrets is required.'}
if(-not $encoded){
    $bytes=New-Object byte[] 48
    $rng=[Security.Cryptography.RandomNumberGenerator]::Create()
    try{$rng.GetBytes($bytes)}finally{$rng.Dispose()}
    $key=[Convert]::ToBase64String($bytes)
    $encoded=[Convert]::ToBase64String([Text.Encoding]::UTF8.GetBytes($key))
    @{apiVersion='v1';kind='Secret';metadata=@{name='ecommerce-secrets';namespace='default'};data=@{'internal-service-key'=$encoded}} |
        ConvertTo-Json -Depth 5 -Compress | kubectl --context=minikube apply --server-side --field-manager=ecommerce-internal-auth -f -
    if($LASTEXITCODE -ne 0){throw 'Could not initialize internal authentication key.'}
}
$key=[Text.Encoding]::UTF8.GetString([Convert]::FromBase64String(($encoded -join '').Trim()))
if($key.Length -lt 32){throw 'Internal service key must contain at least 32 characters.'}
# Keep the ignored Compose environment aligned; never print credential values.
$dotenv=Join-Path (Split-Path $PSScriptRoot -Parent) '.env'
$contents=if(Test-Path -LiteralPath $dotenv){[IO.File]::ReadAllText($dotenv)}else{''}
if($contents -match '(?m)^INTERNAL_SERVICE_KEY='){$contents=[regex]::Replace($contents,'(?m)^INTERNAL_SERVICE_KEY=[^\r\n]*',('INTERNAL_SERVICE_KEY='+$key))}
else{$contents=$contents.TrimEnd()+"`r`nINTERNAL_SERVICE_KEY=$key`r`n"}
[IO.File]::WriteAllText($dotenv,$contents,[Text.UTF8Encoding]::new($false))
Write-Output 'Internal service authentication is configured.'
