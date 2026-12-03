param([ValidateSet('Vpa','Both')][string]$Mode='Both')
$ErrorActionPreference='Stop'
& "$PSScriptRoot/Verify-ScalingMode.ps1" -Mode $Mode
$root=Split-Path $PSScriptRoot -Parent
$stamp=Get-Date -Format yyyyMMddHHmmss
$name='vpa-verification-'+$stamp+'-'+[Guid]::NewGuid().ToString('N').Substring(0,6)
$resultPath=Join-Path $root "benchmarks/results/vpa-automatic-$stamp.json"
$owner='ecommerce-vpa-verification'
$result=[ordered]@{startedUtc=[DateTime]::UtcNow.ToString('o');mode='InPlaceOrRecreate';controlledResources=@('memory');canary=$name;passed=$false}
$result.scalingMode=$Mode
$created=$false
function Read-ResizeKube([string[]]$Arguments){
    $body=& kubectl --context=minikube --namespace=default --request-timeout=10s @Arguments -o json
    if($LASTEXITCODE -ne 0){throw 'VPA verification observation failed'}
    return (($body -join "`n")|ConvertFrom-Json)
}
function Memory-Bytes([string]$Quantity){
    if($Quantity -notmatch '^([0-9.]+)(Ki|Mi|Gi|K|M|G)?$'){throw "Unexpected memory quantity: $Quantity"}
    $factor=switch($Matches[2]){'Ki'{1024};'Mi'{1048576};'Gi'{1073741824};'K'{1000};'M'{1000000};'G'{1000000000};default{1}}
    return [double]$Matches[1]*$factor
}
function Snapshot-Pod($Pod){
    return @{name=$Pod.metadata.name;uid=$Pod.metadata.uid;resources=$Pod.spec.containers[0].resources;
        restarts=$Pod.status.containerStatuses[0].restartCount;statusResources=$Pod.status.containerStatuses[0].resources;
        allocatedResources=$Pod.status.containerStatuses[0].allocatedResources;conditions=$Pod.status.conditions}
}
function Save-ResizeResult {$result|ConvertTo-Json -Depth 30|Set-Content -LiteralPath $resultPath -Encoding UTF8}
try {
    $apps=@('product-service','inventory-service','user-service','order-service','api-gateway')
    $policies=Read-ResizeKube @('get','vpa')
    $hpas=Read-ResizeKube @('get','hpa')
    $budgets=Read-ResizeKube @('get','pdb')
    $result.policies=@()
    foreach($app in $apps){
        $vpa=$policies.items|Where-Object {$_.metadata.name -eq "$app-vpa"}
        $hpa=$hpas.items|Where-Object {$_.spec.scaleTargetRef.name -eq $app}
        $budget=$budgets.items|Where-Object {$_.metadata.name -eq $app}
        $policy=@($vpa.spec.resourcePolicy.containerPolicies)
        if(-not $vpa -or $vpa.spec.updatePolicy.updateMode -ne 'InPlaceOrRecreate' -or $policy.Count -ne 1 -or
            @($policy[0].controlledResources).Count -ne 1 -or $policy[0].controlledResources[0] -ne 'memory' -or
            $policy[0].controlledValues -ne 'RequestsAndLimits'){throw "VPA resource ownership is incorrect: $app"}
        $expectedMaxReplicas=if($app -in @('product-service','api-gateway')){5}else{3}
        $expectedMinReplicas=2
        if($Mode -eq 'Both' -and (-not $hpa -or $hpa.spec.minReplicas -ne $expectedMinReplicas -or $hpa.spec.maxReplicas -ne $expectedMaxReplicas -or
           @($hpa.spec.metrics).Count -ne 1 -or $hpa.spec.metrics[0].resource.name -ne 'cpu')){throw "HPA resource ownership is incorrect: $app"}
        if($Mode -eq 'Vpa' -and $hpa){throw "HPA must be disabled for VPA-only: $app"}
        if(-not $budget -or $budget.spec.minAvailable -ne 2){throw "Voluntary VPA eviction must preserve two ready replicas: $app"}
        $result.policies+=@{application=$app;vpa=$vpa.spec;hpa=$hpa.spec;disruptionBudget=$budget.spec}
    }
    $gateway=Read-ResizeKube @('get','deployment','api-gateway')
    $template=$gateway.spec.template|ConvertTo-Json -Depth 30|ConvertFrom-Json
    $template.metadata.labels=@{app=$name;'ecommerce.local/vertical-scaling'='enabled';'app.kubernetes.io/part-of'=$owner}
    $template.metadata.annotations=@{}
    $container=$template.spec.containers[0]
    $container.name='canary'
    # A deliberately under-requested isolated gateway, never selected by the
    # application's Service. It has no external traffic or business writes.
    $container.resources=@{requests=@{cpu='100m';memory='96Mi'};limits=@{cpu='1000m';memory='256Mi'}}
    $container.resizePolicy=@(@{resourceName='memory';restartPolicy='NotRequired'})
    $deployment=@{apiVersion='apps/v1';kind='Deployment';metadata=@{name=$name;namespace='default';labels=@{'app.kubernetes.io/part-of'=$owner}}
        spec=@{replicas=1;selector=@{matchLabels=@{app=$name}};template=$template}}
    $deployment|ConvertTo-Json -Depth 35|kubectl --context=minikube apply -f -
    if($LASTEXITCODE -ne 0){throw 'VPA verification canary creation failed'}
    $created=$true
    kubectl --context=minikube -n default rollout status "deployment/$name" --timeout=180s
    if($LASTEXITCODE -ne 0){throw 'VPA verification canary did not become ready'}
    $initial=(Read-ResizeKube @('get','pods','-l',"app=$name")).items|Where-Object {-not $_.metadata.deletionTimestamp}|Select-Object -First 1
    $result.before=Snapshot-Pod $initial
    $initialBytes=Memory-Bytes $initial.spec.containers[0].resources.limits.memory
    $canaryVpa=@{apiVersion='autoscaling.k8s.io/v1';kind='VerticalPodAutoscaler';metadata=@{name=$name;namespace='default';labels=@{'app.kubernetes.io/part-of'=$owner}}
        spec=@{targetRef=@{apiVersion='apps/v1';kind='Deployment';name=$name};updatePolicy=@{updateMode='InPlaceOrRecreate';minReplicas=1}
        resourcePolicy=@{containerPolicies=@(@{containerName='canary';controlledResources=@('memory');controlledValues='RequestsAndLimits';minAllowed=@{memory='128Mi'};maxAllowed=@{memory='192Mi'}})}}}
    $canaryVpa|ConvertTo-Json -Depth 20|kubectl --context=minikube apply -f -
    if($LASTEXITCODE -ne 0){throw 'VPA canary policy creation failed'}
    $clock=[Diagnostics.Stopwatch]::StartNew();$observations=@();Save-ResizeResult
    $pageSize=& kubectl --context=minikube -n default --request-timeout=10s exec $initial.metadata.name -- getconf PAGESIZE
    if($LASTEXITCODE -ne 0 -or "$pageSize" -notmatch '^\d+$' -or [double]$pageSize -le 0){throw 'Cannot determine the kernel memory page size'}
    $result.kernelPageSizeBytes=[double]$pageSize
    while($clock.Elapsed.TotalSeconds -lt 480){
        $pods=Read-ResizeKube @('get','pods','-l',"app=$name")
        $current=$pods.items|Where-Object {-not $_.metadata.deletionTimestamp}|Select-Object -First 1
        $policy=Read-ResizeKube @('get','vpa',$name)
        $entry=@{elapsedSeconds=[Math]::Round($clock.Elapsed.TotalSeconds,2);recommendation=$policy.status.recommendation;pod=if($current){Snapshot-Pod $current}else{$null}}
        $observations+=$entry;$result.observations=$observations;Save-ResizeResult
        $ready=$current -and @($current.status.conditions|Where-Object {$_.type -eq 'Ready' -and $_.status -eq 'True'}).Count -gt 0
        if($ready -and (Memory-Bytes $current.spec.containers[0].resources.limits.memory) -gt $initialBytes){
            $limit=& kubectl --context=minikube -n default --request-timeout=10s exec $current.metadata.name -- cat /sys/fs/cgroup/memory.max
            # cgroup memory.max is rounded down to whole kernel pages. VPA's
            # proportional request/limit calculation may produce fractional MiB.
            $declaredBytes=Memory-Bytes $current.spec.containers[0].resources.limits.memory
            $expectedKernelBytes=[Math]::Floor($declaredBytes/[double]$pageSize)*[double]$pageSize
            if($LASTEXITCODE -eq 0 -and "$limit" -match '^\d+$' -and [double]$limit -eq $expectedKernelBytes -and [double]$limit -gt $initialBytes){
                $result.after=Snapshot-Pod $current;$result.kernelMemoryLimitBytes=[double]$limit
                $result.declaredMemoryLimitBytes=$declaredBytes
                $result.appliedAfterSeconds=[Math]::Round($clock.Elapsed.TotalSeconds,2)
                $result.inPlace=$initial.metadata.uid -eq $current.metadata.uid -and $initial.status.containerStatuses[0].restartCount -eq $current.status.containerStatuses[0].restartCount
                if($current.spec.containers[0].resources.requests.cpu -ne '100m' -or $current.spec.containers[0].resources.limits.cpu -ne '1'){throw 'VPA changed CPU ownership on the canary'}
                $cpuMax=& kubectl --context=minikube -n default --request-timeout=10s exec $current.metadata.name -- cat /sys/fs/cgroup/cpu.max
                if($LASTEXITCODE -ne 0 -or "$cpuMax".Trim() -ne '100000 100000'){throw 'Kernel CPU quota changed on the VPA canary'}
                $result.kernelCpuMax="$cpuMax".Trim()
                $result.passed=$true;break
            }
        }
        if($observations.Count%6 -eq 1){Write-Output "Waiting for automatic memory resize; elapsed $([Math]::Round($clock.Elapsed.TotalSeconds))s"}
        Start-Sleep -Seconds 5
    }
    if(-not $result.passed){throw 'No automatically applied kernel memory increase was observed within eight minutes'}
    # Exercise the real admission webhook without creating another running Pod.
    # The Deployment fallback still requests 96Mi. A server dry-run cannot be
    # resized later by the updater, so a changed result proves admission works.
    $admissionSpec=$current.spec|ConvertTo-Json -Depth 35|ConvertFrom-Json
    $admissionSpec.PSObject.Properties.Remove('nodeName')
    $admissionSpec.containers[0].resources.requests.memory='96Mi'
    $admissionSpec.containers[0].resources.limits.memory='256Mi'
    $admissionPod=@{apiVersion='v1';kind='Pod';metadata=@{name="$name-admission";namespace='default';labels=$current.metadata.labels;ownerReferences=$current.metadata.ownerReferences};spec=$admissionSpec}
    $admittedBody=$admissionPod|ConvertTo-Json -Depth 40|kubectl --context=minikube -n default create --dry-run=server -f - -o json
    if($LASTEXITCODE -ne 0){throw 'VPA admission server dry-run failed'}
    $admitted=$admittedBody|ConvertFrom-Json
    $admittedResources=$admitted.spec.containers[0].resources
    if((Memory-Bytes $admittedResources.requests.memory) -le (96*1048576) -or
       (Memory-Bytes $admittedResources.limits.memory) -le (256*1048576) -or
       $admittedResources.requests.cpu -ne '100m' -or $admittedResources.limits.cpu -ne '1'){
        throw 'The real VPA admission webhook did not apply memory-only resources to a new Pod'
    }
    $result.admissionVerified=$true;$result.admittedPodResources=$admittedResources
    $productionPods=Read-ResizeKube @('get','pods')
    $result.applicationResources=@()
    foreach($pod in ($productionPods.items|Where-Object {-not $_.metadata.deletionTimestamp -and $_.metadata.labels.app -in $apps})){
        $resources=$pod.spec.containers[0].resources
        if($resources.requests.cpu -ne '250m' -or $resources.limits.cpu){
            $result.passed=$false;throw "CPU ownership changed on application Pod $($pod.metadata.name)"
        }
        $productionCpu=& kubectl --context=minikube -n default --request-timeout=10s exec $pod.metadata.name -- cat /sys/fs/cgroup/cpu.max
        if($LASTEXITCODE -ne 0 -or "$productionCpu".Trim() -notmatch '^max\s+\d+$'){
            $result.passed=$false;throw "Application Pod has an unexpected kernel CPU quota: $($pod.metadata.name)"
        }
        $result.applicationResources+=@{application=$pod.metadata.labels.app;pod=$pod.metadata.name;resources=$resources;kernelCpuMax="$productionCpu".Trim()}
    }
    $result.resourceOwnershipVerified=$true
    $result.cpuHpaMemoryVpaOwnershipVerified=$Mode -eq 'Both'
    Write-Output "Automatic VPA memory resize verified; in-place=$($result.inPlace), applied after $($result.appliedAfterSeconds)s"
} catch {$result.passed=$false;$result.error=$_.Exception.Message;throw}
finally {
    if($created){
        kubectl --context=minikube -n default delete vpa $name --ignore-not-found --wait=true --timeout=60s
        $vpaDeleted=$LASTEXITCODE -eq 0
        kubectl --context=minikube -n default delete deployment $name --ignore-not-found --wait=true --timeout=90s
        $result.cleanupCompleted=$vpaDeleted -and $LASTEXITCODE -eq 0
        if(-not $result.cleanupCompleted){$result.passed=$false}
    }
    $result.finishedUtc=[DateTime]::UtcNow.ToString('o');Save-ResizeResult
    Write-Output $resultPath
}
if(-not $result.passed){throw 'Automatic VPA verification failed'}
