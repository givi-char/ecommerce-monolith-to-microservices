param([switch]$RegistrationOnly)
$ErrorActionPreference='Stop'
Push-Location (Split-Path $PSScriptRoot -Parent)
try {
    & ./scripts/Ensure-DatabaseForward.ps1
    $encoded=kubectl --context=minikube get secret ecommerce-secrets -o jsonpath='{.data.db-password}'
    if($LASTEXITCODE -ne 0){throw 'Fixture administration credential unavailable'}
    $env:DIAGNOSTIC_DB_PASSWORD=[Text.Encoding]::UTF8.GetString([Convert]::FromBase64String($encoded))
    $env:DIAGNOSTIC_JDBC_URL='jdbc:mysql://127.0.0.1:13306/ecommerce?sslMode=DISABLED&allowPublicKeyRetrieval=true'
    $env:DIAGNOSTIC_JDBC_JAR=Join-Path $env:USERPROFILE '.m2/repository/com/mysql/mysql-connector-j/9.7.0/mysql-connector-j-9.7.0.jar'
    $internalEncoded=kubectl --context=minikube get secret ecommerce-secrets -o jsonpath='{.data.internal-service-key}'
    if($LASTEXITCODE -ne 0 -or -not $internalEncoded){throw 'Internal credential unavailable'}
    $env:FUNCTIONAL_INTERNAL_SERVICE_KEY=[Text.Encoding]::UTF8.GetString([Convert]::FromBase64String($internalEncoded))
    # Earlier reports did not know the ID when a timed-out registration committed.
    # Reconcile only the exact marked email belonging to a finished failed run.
    foreach($file in (Get-ChildItem benchmarks/results -Filter 'functional-*.json')) {
        $previous=Get-Content $file.FullName -Raw | ConvertFrom-Json
        if($previous.finishedUtc -and $previous.cleanupCompleted -eq $false -and -not $previous.fixtureCleanupReconciled) {
            $age=([DateTime]::UtcNow-([DateTime]$previous.finishedUtc).ToUniversalTime()).TotalSeconds
            if($age -lt 60){Start-Sleep -Seconds ([Math]::Ceiling(60-$age))}
            if(@($previous.fixtureProducts).Count -gt 0){
                java --class-path $env:DIAGNOSTIC_JDBC_JAR scripts/Benchmark-Fixture.java clean $previous.fixtureProducts[0] @($previous.fixtureUsers)
                if($LASTEXITCODE -ne 0){throw 'Prior functional product/user cleanup failed'}
            } else {
                foreach($id in $previous.fixtureUsers){
                    java --class-path $env:DIAGNOSTIC_JDBC_JAR scripts/Benchmark-Fixture.java clean-user $id
                    if($LASTEXITCODE -ne 0){throw 'Prior functional user cleanup failed'}
                }
            }
            $previous | Add-Member -NotePropertyName fixtureCleanupReconciled -NotePropertyValue $true -Force
            $previous | ConvertTo-Json -Depth 20 | Set-Content $file.FullName -Encoding UTF8
        }
        if($previous.finishedUtc -and $previous.error -eq 'admin registered' -and @($previous.fixtureUsers).Count -eq 0 -and -not $previous.registrationFixtureReconciled) {
            $stamp=$file.BaseName.Substring('functional-'.Length)
            if($stamp -notmatch '^\d{4}-\d{2}-\d{2}T\d{2}-\d{2}-\d{2}-\d{3}Z$'){throw 'Unexpected functional report timestamp'}
            java --class-path $env:DIAGNOSTIC_JDBC_JAR scripts/Benchmark-Fixture.java clean-user-email 0 "loadtest+$stamp-admin@example.invalid"
            if($LASTEXITCODE -ne 0){throw 'Failed registration fixture reconciliation failed'}
            $previous | Add-Member -NotePropertyName registrationFixtureReconciled -NotePropertyValue $true -Force
            $previous | ConvertTo-Json -Depth 20 | Set-Content $file.FullName -Encoding UTF8
        }
    }
    if($RegistrationOnly){$env:FUNCTIONAL_REGISTRATION_ONLY='true'}
    node benchmarks/functional-verification.mjs
    if($LASTEXITCODE -ne 0){throw 'Functional/security verification failed; inspect its saved result.'}
} finally {Remove-Item Env:DIAGNOSTIC_DB_PASSWORD,Env:FUNCTIONAL_INTERNAL_SERVICE_KEY,Env:FUNCTIONAL_REGISTRATION_ONLY -ErrorAction SilentlyContinue;Pop-Location}
