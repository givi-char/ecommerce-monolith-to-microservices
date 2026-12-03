[CmdletBinding(SupportsShouldProcess=$true)]
param([Parameter(Mandatory=$true)][ValidateSet('Hpa','Vpa','Both')][string]$Mode)
$ErrorActionPreference='Stop'
$root=Split-Path $PSScriptRoot -Parent
$apps=@('product-service','inventory-service','user-service','order-service','api-gateway')
$mutex=[Threading.Mutex]::new($false,'Local\EcommerceBackendScalingMode')
$locked=$false;$started=$false
function Read-ModeKube([string[]]$Arguments){
    $body=kubectl --context=minikube -n default --request-timeout=15s @Arguments -o json
    if($LASTEXITCODE -ne 0){throw 'Scaling mode inspection failed'}
    if(($body -join '').Trim()){return (($body -join "`n")|ConvertFrom-Json)}
}
function Apply-ModeObject($Object){
    $Object|ConvertTo-Json -Depth 40|kubectl --context=minikube -n default apply -f -
    if($LASTEXITCODE -ne 0){throw 'Scaling mode update failed'}
}
function Save-Mode([string]$Phase){
    Apply-ModeObject @{apiVersion='v1';kind='ConfigMap';metadata=@{name='ecommerce-scaling-mode';namespace='default';labels=@{'app.kubernetes.io/part-of'='ecommerce-autoscaling'}};
        data=@{mode=$Mode;phase=$Phase;updatedUtc=[DateTime]::UtcNow.ToString('o')}}
}
function Patch-ModeDeployment([string]$App,$Patch){
    $path=[IO.Path]::GetTempFileName()
    try{
        [IO.File]::WriteAllText($path,($Patch|ConvertTo-Json -Depth 25),[Text.UTF8Encoding]::new($false))
        kubectl --context=minikube -n default patch deployment $App --type=strategic --patch-file=$path
        if($LASTEXITCODE -ne 0){throw "Memory policy patch failed: $App"}
    }finally{Remove-Item -LiteralPath $path -ErrorAction SilentlyContinue}
}
Push-Location $root
try{
    try{$locked=$mutex.WaitOne(0)}catch [Threading.AbandonedMutexException]{$locked=$true}
    if(-not $locked){throw 'Another scaling mode transition is running'}
    $state=Read-ModeKube @('get','configmap','ecommerce-scaling-mode','--ignore-not-found')
    if($state -and $state.metadata.labels.'app.kubernetes.io/part-of' -ne 'ecommerce-autoscaling'){throw 'Unmanaged scaling mode ConfigMap'}
    $hpas=Read-ModeKube @('get','hpa');$vpas=Read-ModeKube @('get','vpa')
    foreach($app in $apps){
        $deployment=Read-ModeKube @('get','deployment',$app)
        if($deployment.spec.strategy.rollingUpdate.maxUnavailable -ne 0 -or $deployment.spec.strategy.rollingUpdate.maxSurge -ne 1 -or
           $deployment.spec.template.spec.containers[0].name -ne $app){throw "Unexpected application rollout strategy/container: $app"}
        $namedHpa=$hpas.items|Where-Object {$_.metadata.name -eq "$app-hpa"}
        if($namedHpa -and $namedHpa.spec.scaleTargetRef.name -ne $app){throw "HPA name is owned by another target: $app"}
        $otherHpa=@($hpas.items|Where-Object {$_.spec.scaleTargetRef.name -eq $app -and $_.metadata.name -ne "$app-hpa"})
        $otherVpa=@($vpas.items|Where-Object {$_.spec.targetRef.name -eq $app -and $_.metadata.name -ne "$app-vpa"})
        if($otherHpa.Count -or $otherVpa.Count){throw "Unrecognized autoscaler targets $app"}
        $vpa=$vpas.items|Where-Object {$_.metadata.name -eq "$app-vpa"}
        if($vpa -and ($vpa.spec.targetRef.name -ne $app -or $vpa.metadata.labels.'app.kubernetes.io/part-of' -ne 'ecommerce-autoscaling')){throw "Unmanaged VPA policy: $app"}
        if($Mode -ne 'Hpa' -and -not $vpa -and -not (Test-Path (Join-Path $root 'k8s/vpa/application-vpas.yaml'))){throw "VPA policy manifest is unavailable: $app"}
    }
    $modeYaml=$null
    if($Mode -ne 'Hpa'){
        $modeYaml=[IO.File]::ReadAllText((Join-Path $root 'k8s/vpa/application-vpas.yaml'))
        $modeYaml|kubectl --context=minikube -n default apply --dry-run=server -f -|Out-Null
        if($LASTEXITCODE -ne 0){throw 'Requested VPA mode validation failed'}
    }
    foreach($file in @('k8s/application-disruption-budgets.yaml')+@($apps|ForEach-Object {"k8s/$_-hpa.yaml"})){
        kubectl --context=minikube -n default apply --dry-run=server -f $file|Out-Null
        if($LASTEXITCODE -ne 0){throw "Scaling policy validation failed: $file"}
    }
    if(-not $PSCmdlet.ShouldProcess('five applications in the minikube/default namespace',"Select $Mode autoscaling")){return}
    $started=$true;Save-Mode 'Applying'
    if($Mode -eq 'Hpa'){
        # HPA-only has no active VPA policies or memory recommendations.
        foreach($app in $apps){
            kubectl --context=minikube -n default delete vpa "$app-vpa" --ignore-not-found|Out-Null
            if($LASTEXITCODE -ne 0){throw "VPA policy removal failed: $app"}
        }
    }else{
        # Recreate VPA policies from the checked-in bounds when memory autoscaling is selected.
        $modeYaml|kubectl --context=minikube -n default apply -f -
        if($LASTEXITCODE -ne 0){throw 'VPA mode update failed'}
    }
    kubectl --context=minikube -n default apply -f k8s/application-disruption-budgets.yaml|Out-Null
    if($LASTEXITCODE -ne 0){throw 'Disruption budget update failed'}
    foreach($app in $apps){
        if($Mode -eq 'Vpa'){
            kubectl --context=minikube -n default delete hpa "$app-hpa" --ignore-not-found|Out-Null
            if($LASTEXITCODE -ne 0){throw "HPA disable failed: $app"}
            kubectl --context=minikube -n default scale "deployment/$app" --replicas=2|Out-Null
            if($LASTEXITCODE -ne 0){throw "Fixed replica count failed: $app"}
        }else{
            kubectl --context=minikube -n default apply -f "k8s/$app-hpa.yaml"|Out-Null
            if($LASTEXITCODE -ne 0){throw "HPA enable failed: $app"}
        }
        if($Mode -eq 'Hpa'){
            # Roll back VPA-mutated live Pods to the declared static RAM budget.
            $yaml=([IO.File]::ReadAllText((Join-Path $root "k8s/$app.yaml")) -split '(?m)^---\s*$')[0]
            $body=$yaml|kubectl --context=minikube -n default create --dry-run=client -f - -o json
            if($LASTEXITCODE -ne 0){throw 'Cannot read fallback resources'}
            $resources=(($body -join "`n")|ConvertFrom-Json).spec.template.spec.containers[0].resources
            $patch=@{spec=@{template=@{metadata=@{annotations=@{'ecommerce.local/fixed-memory'='true'}};spec=@{containers=@(@{name=$app;resources=$resources})}}}}
            $pods=Read-ModeKube @('get','pods','-l',"app=$app")
            $drift=@($pods.items|Where-Object {-not $_.metadata.deletionTimestamp -and
                ($_.spec.containers[0].resources.requests.memory -ne $resources.requests.memory -or
                 $_.spec.containers[0].resources.limits.memory -ne $resources.limits.memory)})
            if($drift.Count){$patch.spec.template.metadata.annotations['ecommerce.local/fixed-memory-generation']=[Guid]::NewGuid().ToString('N')}
            Patch-ModeDeployment $app $patch
        }else{
            # A template change re-admits Pods through the enabled VPA webhook.
            $patch=@{spec=@{template=@{metadata=@{annotations=@{'ecommerce.local/fixed-memory'=$null;'ecommerce.local/fixed-memory-generation'=$null}}}}}
            Patch-ModeDeployment $app $patch
        }
        kubectl --context=minikube -n default rollout status "deployment/$app" --timeout=300s
        if($LASTEXITCODE -ne 0){throw "Scaling transition rollout failed: $app"}
    }
    & ./scripts/Verify-ScalingMode.ps1 -Mode $Mode
    Save-Mode 'Ready';Write-Output "Selected scaling mode: $Mode"
}catch{
    if($started){try{Save-Mode 'Failed'}catch{Write-Warning 'Could not persist failed mode transition'}}
    throw
}finally{if($locked){$mutex.ReleaseMutex()};$mutex.Dispose();Pop-Location}
