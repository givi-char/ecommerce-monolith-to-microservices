param([ValidateSet('Hpa','Vpa','Both')][string]$Mode)
$ErrorActionPreference='Stop'
if(-not $Mode){$Mode=& "$PSScriptRoot/Get-ScalingMode.ps1"}
function Read-ScalingObject([string[]]$Arguments){
    $body=kubectl --context=minikube -n default --request-timeout=15s @Arguments -o json
    if($LASTEXITCODE -ne 0){throw 'Scaling verification read failed'}
    return (($body -join "`n")|ConvertFrom-Json)
}
$hpas=Read-ScalingObject @('get','hpa');$vpas=Read-ScalingObject @('get','vpa');$pods=Read-ScalingObject @('get','pods')
foreach($app in @('product-service','inventory-service','user-service','order-service','api-gateway')){
    $isFrontDoor=$app -in @('product-service','api-gateway')
    $expectedCpuTarget=if($isFrontDoor){15}else{70}
    $expectedMaxReplicas=3
    $expectedMinReplicas=2
    $expectedScaleUpPods=1
    $expectedScaleDownPods=if($isFrontDoor){2}else{1}
    $expectedScaleDownPeriod=if($isFrontDoor){30}else{60}
    $expectedScaleDownStabilization=if($isFrontDoor){300}else{60}
    $d=Read-ScalingObject @('get','deployment',$app)
    $h=@($hpas.items|Where-Object {$_.spec.scaleTargetRef.name -eq $app})
    $v=@($vpas.items|Where-Object {$_.spec.targetRef.name -eq $app})
    if($Mode -eq 'Vpa'){
        if($h.Count -ne 0 -or $d.spec.replicas -ne 2 -or $d.status.readyReplicas -ne 2){throw "VPA-only requires two ready replicas and no HPA: $app"}
    }else{
        if($h.Count -ne 1 -or $h[0].spec.minReplicas -ne $expectedMinReplicas -or $h[0].spec.maxReplicas -ne $expectedMaxReplicas -or
            @($h[0].spec.metrics).Count -ne 1 -or $h[0].spec.metrics[0].resource.name -ne 'cpu' -or
            $h[0].spec.metrics[0].resource.target.averageUtilization -ne $expectedCpuTarget -or
            $h[0].spec.behavior.scaleUp.stabilizationWindowSeconds -ne 0 -or
            @($h[0].spec.behavior.scaleUp.policies).Count -ne 1 -or
            $h[0].spec.behavior.scaleUp.policies[0].type -ne 'Pods' -or
            $h[0].spec.behavior.scaleUp.policies[0].value -ne $expectedScaleUpPods -or
            $h[0].spec.behavior.scaleUp.policies[0].periodSeconds -ne 5 -or
            $h[0].spec.behavior.scaleDown.stabilizationWindowSeconds -ne $expectedScaleDownStabilization -or
            @($h[0].spec.behavior.scaleDown.policies).Count -ne 1 -or
            $h[0].spec.behavior.scaleDown.policies[0].type -ne 'Pods' -or
            $h[0].spec.behavior.scaleDown.policies[0].value -ne $expectedScaleDownPods -or
            $h[0].spec.behavior.scaleDown.policies[0].periodSeconds -ne $expectedScaleDownPeriod){throw "Invalid CPU HPA: $app"}
    }
    if($Mode -eq 'Hpa'){
        if($v.Count -ne 0){throw "HPA-only mode must not retain VPA policies: $app"}
    }else{
        if($v.Count -ne 1 -or $v[0].spec.updatePolicy.updateMode -ne 'InPlaceOrRecreate'){throw "Unexpected VPA mode: $app"}
        $p=@($v[0].spec.resourcePolicy.containerPolicies)
        if($p.Count -ne 1 -or @($p[0].controlledResources).Count -ne 1 -or $p[0].controlledResources[0] -ne 'memory' -or $p[0].controlledValues -ne 'RequestsAndLimits'){throw "VPA must control memory only: $app"}
    }
    $live=@($pods.items|Where-Object {$_.metadata.labels.app -eq $app -and -not $_.metadata.deletionTimestamp})
    if($live.Count -lt 2){throw "Missing application replicas: $app"}
    foreach($pod in $live){
        $r=$pod.spec.containers[0].resources
        if($r.requests.cpu -ne '250m' -or $r.limits.cpu){throw "CPU policy changed: $app"}
        if($Mode -eq 'Hpa'){
            $request=if($app -eq 'api-gateway'){'256Mi'}else{'320Mi'}
            if($r.requests.memory -ne $request -or $r.limits.memory -ne '512Mi'){throw "Fixed RAM was not restored: $app"}
        }
    }
    Write-Output "Verified $Mode policy and live replicas: $app"
}
