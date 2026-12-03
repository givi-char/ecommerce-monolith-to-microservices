$ErrorActionPreference='Stop'
$root=Split-Path $PSScriptRoot -Parent
$stamp=Get-Date -Format yyyyMMddHHmmss
$name='hpa-verification-'+$stamp+'-'+[Guid]::NewGuid().ToString('N').Substring(0,6)
$path=Join-Path $root "benchmarks/results/hpa-automatic-$stamp.json"
$result=[ordered]@{startedUtc=[DateTime]::UtcNow.ToString('o');canary=$name;passed=$false;observations=@()}
$result.scalingMode=& "$PSScriptRoot/Get-ScalingMode.ps1"
if($result.scalingMode -eq 'Vpa'){throw 'Enable Hpa or Both mode before horizontal scaling verification'}
$created=$false
function Read-Horizontal([string[]]$Arguments){
    $body=kubectl --context=minikube -n default --request-timeout=10s @Arguments -o json
    if($LASTEXITCODE -ne 0){throw 'HPA observation failed'}
    return (($body -join "`n")|ConvertFrom-Json)
}
function Apply-Horizontal($Object){
    $Object|ConvertTo-Json -Depth 25|kubectl --context=minikube -n default apply -f -
    if($LASTEXITCODE -ne 0){throw 'HPA canary creation failed'}
}
try{
    $gateway=Read-Horizontal @('get','deployment','api-gateway')
    $labels=@{app=$name;'app.kubernetes.io/part-of'='ecommerce-hpa-verification'}
    # At most two 0.1-core shell workers, no exposed Service or business writes.
    $container=@{name='canary';image=$gateway.spec.template.spec.containers[0].image;imagePullPolicy='Never';
        command=@('/bin/sh','-c','sleep 15; while [ ! -f /tmp/cpu-stop ]; do :; done; exec sleep 3600');
        resources=@{requests=@{cpu='25m';memory='32Mi'};limits=@{cpu='100m';memory='64Mi'}};
        securityContext=@{allowPrivilegeEscalation=$false;readOnlyRootFilesystem=$true;capabilities=@{drop=@('ALL')}};
        volumeMounts=@(@{name='tmp';mountPath='/tmp'})}
    $deployment=@{apiVersion='apps/v1';kind='Deployment';metadata=@{name=$name;namespace='default';labels=$labels};
        spec=@{replicas=1;selector=@{matchLabels=@{app=$name}};template=@{metadata=@{labels=$labels};spec=@{
            automountServiceAccountToken=$false;securityContext=@{runAsNonRoot=$true;runAsUser=10001;runAsGroup=10001;seccompProfile=@{type='RuntimeDefault'}};
            containers=@($container);volumes=@(@{name='tmp';emptyDir=@{sizeLimit='1Mi'}})}}}}
    Apply-Horizontal $deployment;$created=$true
    Apply-Horizontal @{apiVersion='autoscaling/v2';kind='HorizontalPodAutoscaler';metadata=@{name=$name;namespace='default';labels=$labels};spec=@{
        scaleTargetRef=@{apiVersion='apps/v1';kind='Deployment';name=$name};minReplicas=1;maxReplicas=2;
        metrics=@(@{type='Resource';resource=@{name='cpu';target=@{type='Utilization';averageUtilization=50}}});
        behavior=@{scaleUp=@{stabilizationWindowSeconds=0;policies=@(@{type='Pods';value=1;periodSeconds=15})};
            scaleDown=@{stabilizationWindowSeconds=0;policies=@(@{type='Pods';value=1;periodSeconds=15})}}}}
    $clock=[Diagnostics.Stopwatch]::StartNew();$scaled=$false
    while($clock.Elapsed.TotalSeconds -lt 240){
        $d=Read-Horizontal @('get','deployment',$name);$h=Read-Horizontal @('get','hpa',$name)
        $result.observations+=@{seconds=[Math]::Round($clock.Elapsed.TotalSeconds,2);replicas=$d.spec.replicas;ready=$d.status.readyReplicas;metrics=$h.status.currentMetrics;desired=$h.status.desiredReplicas}
        if($d.spec.replicas -eq 2 -and $d.status.readyReplicas -eq 2){$scaled=$true;$result.scaleUpSeconds=[Math]::Round($clock.Elapsed.TotalSeconds,2);break}
        Start-Sleep -Seconds 5
    }
    if(-not $scaled){throw 'CPU HPA did not automatically produce two ready canary replicas within four minutes'}
    $pods=Read-Horizontal @('get','pods','-l',"app=$name")
    foreach($pod in $pods.items){
        kubectl --context=minikube -n default exec $pod.metadata.name -- touch /tmp/cpu-stop
        if($LASTEXITCODE -ne 0){throw 'Cannot stop canary CPU work'}
    }
    $recovery=[Diagnostics.Stopwatch]::StartNew()
    while($recovery.Elapsed.TotalSeconds -lt 180){
        $d=Read-Horizontal @('get','deployment',$name);$h=Read-Horizontal @('get','hpa',$name)
        $result.observations+=@{recoverySeconds=[Math]::Round($recovery.Elapsed.TotalSeconds,2);replicas=$d.spec.replicas;ready=$d.status.readyReplicas;metrics=$h.status.currentMetrics;desired=$h.status.desiredReplicas}
        if($d.spec.replicas -eq 1 -and $d.status.readyReplicas -eq 1){$result.scaleDownSeconds=[Math]::Round($recovery.Elapsed.TotalSeconds,2);$result.passed=$true;break}
        Start-Sleep -Seconds 5
    }
    if(-not $result.passed){throw 'CPU HPA did not scale down after removing canary load'}
    Write-Output "Automatic CPU HPA verified: 1 -> 2 in $($result.scaleUpSeconds)s, 2 -> 1 in $($result.scaleDownSeconds)s"
}catch{$result.error=$_.Exception.Message;throw}
finally{
    if($created){
        kubectl --context=minikube -n default delete hpa $name --ignore-not-found --wait=true --timeout=30s|Out-Null
        $hpaRemoved=$LASTEXITCODE -eq 0
        kubectl --context=minikube -n default delete deployment $name --ignore-not-found --wait=true --timeout=60s|Out-Null
        $result.cleanupCompleted=$hpaRemoved -and $LASTEXITCODE -eq 0
        if(-not $result.cleanupCompleted){$result.passed=$false}
    }
    $result.finishedUtc=[DateTime]::UtcNow.ToString('o');$result|ConvertTo-Json -Depth 30|Set-Content -LiteralPath $path -Encoding UTF8
    Write-Output $path
}
if(-not $result.passed){throw 'HPA verification failed'}
