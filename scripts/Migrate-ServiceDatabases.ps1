[CmdletBinding(SupportsShouldProcess=$true)]
param()
$ErrorActionPreference='Stop'
$repository=Split-Path $PSScriptRoot -Parent
$business=@('user-service','order-service','inventory-service','product-service')
$apps=$business+@('api-gateway')
$saved=@{};$hpas=@();$desired=@{};$quiesced=$false;$committed=$false;$restored=$false
$mutex=[Threading.Mutex]::new($false,'Local\EcommerceBackendServiceDatabaseCutover')
$ownsMutex=$false
function Read-MigrationKube([string[]]$Arguments){
    $body=kubectl --context=minikube -n default --request-timeout=15s @Arguments -o json
    if($LASTEXITCODE -ne 0){throw 'Migration Kubernetes inspection failed'}
    return (($body -join "`n")|ConvertFrom-Json)
}
function Apply-MigrationObject($Object){
    $Object|ConvertTo-Json -Depth 50|kubectl --context=minikube -n default apply -f -
    if($LASTEXITCODE -ne 0){throw 'Migration object apply failed'}
}
function Deployment-Envelope($Object){return @{apiVersion='apps/v1';kind='Deployment';metadata=@{name=$Object.metadata.name;namespace='default'};spec=$Object.spec}}
function Restore-MigrationHpa{
    foreach($hpa in $hpas){Apply-MigrationObject @{apiVersion='autoscaling/v2';kind='HorizontalPodAutoscaler';metadata=@{name=$hpa.metadata.name;namespace='default'};spec=$hpa.spec}}
}
function Wait-MigrationApp([string]$App){
    kubectl --context=minikube -n default rollout status "deployment/$App" --timeout=300s
    if($LASTEXITCODE -ne 0){throw "Migration deployment is not ready: $App"}
}
Push-Location $repository
try{
    try{$ownsMutex=$mutex.WaitOne(0)}catch [Threading.AbandonedMutexException]{$ownsMutex=$true}
    if(-not $ownsMutex){throw 'Another service database cutover is running'}
    $deployments=(Read-MigrationKube -Arguments (@('get','deployments')+$apps)).items
    foreach($app in $apps){$saved[$app]=($deployments|Where-Object {$_.metadata.name -eq $app})}
    $newCount=0
    foreach($app in $business){
        $service=$app.Replace('-service','')
        $name=($saved[$app].spec.template.spec.containers[0].env|Where-Object {$_.name -eq 'DB_NAME'}).value
        if($name -eq "ecommerce_$service"){$newCount++}
        elseif($name -ne 'ecommerce'){throw "Unrecognized active database on $app"}
    }
    $layout=@(& ./scripts/Invoke-ServiceDatabaseAdmin.ps1 -Operation status)|Where-Object {$_ -like 'LAYOUT *'}|Select-Object -Last 1
    if($newCount -eq 4 -and $layout -eq 'LAYOUT ACTIVE'){
        & ./scripts/Invoke-ServiceDatabaseAdmin.ps1 -Operation verify
        & ./scripts/Verify-Performance.ps1
        Write-Output 'Service database cutover is already active; no data recopied.';return
    }
    if($newCount -ne 0 -or $layout -ne 'LAYOUT UNACTIVATED'){throw 'Unfinished or ambiguous database cutover; refusing to overwrite either data set'}
    # Validate every desired image/config before entering maintenance.
    $runtime=(Read-MigrationKube -Arguments @('get','node','minikube')).status.nodeInfo.containerRuntimeVersion
    foreach($app in $apps){
        $deploymentYaml=([IO.File]::ReadAllText((Join-Path $repository "k8s/$app.yaml")) -split '(?m)^---\s*$')[0]
        $body=$deploymentYaml|kubectl --context=minikube -n default create --dry-run=client -f - -o json
        if($LASTEXITCODE -ne 0){throw "Cannot validate migration deployment: $app"}
        $objects=($body -join "`n")|ConvertFrom-Json
        $desired[$app]=if($objects.kind -eq 'List'){$objects.items|Where-Object {$_.kind -eq 'Deployment'}}else{$objects}
        if($desired[$app].kind -ne 'Deployment' -or $desired[$app].metadata.name -ne $app){throw 'Unexpected migration deployment document'}
        $image=$desired[$app].spec.template.spec.containers[0].image
        if($image -notmatch ('^ecommerce-'+[regex]::Escape($app)+':[A-Za-z0-9_.-]+$')){throw 'Unexpected application image'}
        if($runtime -like 'docker:*'){docker exec minikube docker image inspect $image --format '{{.Id}}'|Out-Null}
        else{docker exec minikube crictl inspecti $image|Out-Null}
        if($LASTEXITCODE -ne 0){throw "Build/load the migration image before cutover: $app"}
    }
    if(-not $PSCmdlet.ShouldProcess('default namespace / four owned MySQL databases','Back up, quiesce applications, copy and validate data, then switch JDBC connections')){return}
    & ./scripts/Invoke-ServiceDatabaseAdmin.ps1 -Operation test
    $directory=[IO.Path]::GetFullPath((Join-Path $repository ('database/backups/db-split-'+(Get-Date -Format yyyyMMddHHmmss)+'-'+[Guid]::NewGuid().ToString('N').Substring(0,8))))
    $allowed=[IO.Path]::GetFullPath((Join-Path $repository 'database/backups'))+[IO.Path]::DirectorySeparatorChar
    if(-not $directory.StartsWith($allowed,[StringComparison]::OrdinalIgnoreCase)){throw 'Migration backup path is outside the private workspace directory'}
    New-Item -ItemType Directory -Force $directory|Out-Null
    $identity=[Security.Principal.WindowsIdentity]::GetCurrent().User
    $acl=New-Object Security.AccessControl.DirectorySecurity;$acl.SetOwner($identity);$acl.SetAccessRuleProtection($true,$false)
    $acl.AddAccessRule((New-Object Security.AccessControl.FileSystemAccessRule($identity,'FullControl','ContainerInherit,ObjectInherit','None','Allow')))
    Set-Acl -LiteralPath $directory -AclObject $acl
    $hpas=@((Read-MigrationKube -Arguments @('get','hpa')).items|Where-Object {$_.spec.scaleTargetRef.kind -eq 'Deployment' -and $_.spec.scaleTargetRef.name -in $apps})
    @{deployments=$deployments;hpas=$hpas}|ConvertTo-Json -Depth 50|Set-Content -LiteralPath (Join-Path $directory 'rollback.json') -Encoding UTF8
    @{phase='PREPARED';createdUtc=[DateTime]::UtcNow.ToString('o')}|ConvertTo-Json|Set-Content -LiteralPath (Join-Path $directory 'state.json')
    $quiesced=$true
    foreach($hpa in $hpas){
        kubectl --context=minikube -n default delete hpa $hpa.metadata.name --wait=true
        if($LASTEXITCODE -ne 0){throw 'Could not suspend an application autoscaler'}
    }
    kubectl --context=minikube -n default scale deployment/api-gateway --replicas=0
    if($LASTEXITCODE -ne 0){throw 'Could not close public traffic for cutover'}
    foreach($app in $business){kubectl --context=minikube -n default scale "deployment/$app" --replicas=0;if($LASTEXITCODE -ne 0){throw 'Could not drain business applications'}}
    $deadline=[DateTime]::UtcNow.AddSeconds(180)
    do{
        $pods=(Read-MigrationKube -Arguments @('get','pods','-l',('app in ('+($apps -join ',')+')'))).items
        if(@($pods).Count -eq 0){break}
        if([DateTime]::UtcNow -gt $deadline){throw 'Applications did not fully drain; no data copied'}
        Start-Sleep -Seconds 3
    }while($true)
    & ./scripts/Backup-LocalDatabase.ps1 -DatabaseName ecommerce
    $env:SERVICE_DATABASE_MAINTENANCE='1'
    & ./scripts/Invoke-ServiceDatabaseAdmin.ps1 -Operation prepare -PrepareCredentials
    $secret=kubectl --context=minikube -n default get secret ecommerce-secrets -o json
    if($LASTEXITCODE -ne 0){throw 'Could not capture private credential recovery material'}
    [IO.File]::WriteAllText((Join-Path $directory 'credentials.json'),($secret -join "`n"),[Text.UTF8Encoding]::new($false))
    & ./scripts/Invoke-ServiceDatabaseAdmin.ps1 -Operation provision
    & ./scripts/Invoke-ServiceDatabaseAdmin.ps1 -Operation verify
    foreach($app in $apps){$desired[$app].spec.replicas=0;Apply-MigrationObject (Deployment-Envelope $desired[$app])}
    foreach($app in $business){
        kubectl --context=minikube -n default scale "deployment/$app" --replicas=2
        if($LASTEXITCODE -ne 0){throw 'Could not start an isolated-database application'}
        Wait-MigrationApp $app
    }
    # Public traffic remains closed until all four backends are healthy.
    & ./scripts/Invoke-ServiceDatabaseAdmin.ps1 -Operation activate
    $committed=$true
    @{phase='COMMITTED';createdUtc=[DateTime]::UtcNow.ToString('o')}|ConvertTo-Json|Set-Content -LiteralPath (Join-Path $directory 'state.json')
    kubectl --context=minikube -n default scale deployment/api-gateway --replicas=2
    if($LASTEXITCODE -ne 0){throw 'Public gateway needs forward recovery; isolated data is retained'}
    Wait-MigrationApp 'api-gateway'
    Restore-MigrationHpa
    & ./scripts/Verify-Performance.ps1
    & ./benchmarks/Run-FunctionalVerification.ps1
    Write-Output 'Four isolated service databases are active; privacy, API contracts and functional checks passed.'
}catch{
    $failure=$_
    if($quiesced -and -not $committed){
        try{
            foreach($app in $apps){kubectl --context=minikube -n default scale "deployment/$app" --replicas=0|Out-Null}
            foreach($app in $apps){Apply-MigrationObject (Deployment-Envelope $saved[$app]);Wait-MigrationApp $app}
            Restore-MigrationHpa;$restored=$true
            Write-Warning 'Pre-commit migration failed; original deployments and data source were restored.'
        }catch{Write-Warning "Automatic rollback needs recovery using private database/backups snapshots: $($_.Exception.Message)"}
    }elseif($committed){
        # Once public writes may be accepted, never roll back to a stale copy.
        try{Restore-MigrationHpa}catch{Write-Warning 'Autoscaler restoration needs forward recovery'}
        Write-Warning 'Cutover was committed. Retaining the isolated databases for forward recovery; original data was not overwritten.'
    }
    throw $failure
}finally{
    Remove-Item Env:SERVICE_DATABASE_MAINTENANCE -ErrorAction SilentlyContinue
    if($ownsMutex){$mutex.ReleaseMutex()};$mutex.Dispose()
    Pop-Location
}
