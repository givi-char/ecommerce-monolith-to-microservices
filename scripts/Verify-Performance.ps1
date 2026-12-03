$ErrorActionPreference = 'Stop'
& "$PSScriptRoot/Verify-ScalingMode.ps1"
function Get-ClusterJson([string]$Url) {
    $body = kubectl --context=minikube exec deployment/api-gateway -- curl --fail --silent --show-error --max-time 10 $Url
    if ($LASTEXITCODE -ne 0) { throw "Request failed: $Url" }
    return ($body -join "`n") | ConvertFrom-Json
}
foreach ($application in @('product-service','inventory-service','user-service','order-service','api-gateway')) {
    kubectl --context=minikube rollout status "deployment/$application" --timeout=180s
    if ($LASTEXITCODE -ne 0) { throw "Rollout incomplete: $application" }
    $deploymentBody=kubectl --context=minikube -n default get deployment $application -o json
    if($LASTEXITCODE -ne 0){throw "Cannot inspect CPU burst policy: $application"}
    $resources=($deploymentBody|ConvertFrom-Json).spec.template.spec.containers[0].resources
        if($resources.requests.cpu -ne '250m' -or $resources.limits.cpu){throw "Unexpected CPU request or burst cap: $application"}
    $jvm=(($deploymentBody|ConvertFrom-Json).spec.template.spec.containers[0].env|Where-Object {$_.name -eq 'JDK_JAVA_OPTIONS'}).value
    if($jvm -notmatch '(?:^|\s)-XX:ReservedCodeCacheSize=128m(?:\s|$)'){throw "Unexpected JVM code-cache budget: $application"}
    if($jvm -notmatch '(?:^|\s)-XX:\+UseG1GC(?:\s|$)' -or $jvm -notmatch '(?:^|\s)-XX:MaxGCPauseMillis=100(?:\s|$)' -or $jvm -match 'UseSerialGC'){
        throw "Unexpected GC policy: $application"
    }
    if($application -ne 'api-gateway'){
        $service=$application.Replace('-service','');$schema="ecommerce_$service"
        $settings=($deploymentBody|ConvertFrom-Json).spec.template.spec.containers[0].env
        if(($settings|Where-Object {$_.name -eq 'DB_NAME'}).value -ne $schema -or
           ($settings|Where-Object {$_.name -eq 'DB_USER'}).value -ne "${schema}_svc" -or
           ($settings|Where-Object {$_.name -eq 'SPRING_DATASOURCE_URL'}).value -notmatch ('/'+[regex]::Escape($schema)+'(?:\?|$)') -or
           ($settings|Where-Object {$_.name -eq 'DB_PASSWORD'}).valueFrom.secretKeyRef.key -ne "$service-isolated-db-password"){
            throw "Runtime database isolation configuration is incorrect: $application"
        }
    }
    $budgetBody=kubectl --context=minikube get pdb $application -o json
    if($LASTEXITCODE -ne 0) { throw "Disruption budget unavailable: $application" }
    $budget=$budgetBody | ConvertFrom-Json
    if($budget.spec.minAvailable -ne 2 -or $budget.spec.selector.matchLabels.app -ne $application) {
        throw "Invalid disruption budget: $application"
    }
}
$page = Get-ClusterJson 'http://api-gateway:8090/api/v1/products/paged?page=0&size=20'
if ($page.content.Count -ne 20) { throw 'Product page contract failed.' }
$product = Get-ClusterJson 'http://api-gateway:8090/api/v1/products/1?fresh=true'
if ($product.id -ne 1) { throw 'Fresh product contract failed.' }
$inventory = Get-ClusterJson 'http://api-gateway:8090/api/v1/products/1/inventory'
if ($inventory.productId -ne 1) { throw 'Product-to-inventory REST request failed.' }
$podBody=kubectl --context=minikube -n default get pods -o json
if($LASTEXITCODE -ne 0){throw 'Cannot inspect backend connection lifecycle'}
$backendPods=($podBody|ConvertFrom-Json).items
foreach($application in @('product-service','inventory-service','user-service','order-service','api-gateway')){
    $candidate=$backendPods|Where-Object {$_.metadata.labels.app -eq $application -and -not $_.metadata.deletionTimestamp -and
        @($_.status.conditions|Where-Object {$_.type -eq 'Ready' -and $_.status -eq 'True'}).Count -gt 0}|Sort-Object {$_.metadata.creationTimestamp}|Select-Object -First 1
    if(-not $candidate){throw "No ready Pod for CDS verification: $application"}
    $maps=kubectl --context=minikube -n default exec $candidate.metadata.name -c $application -- cat /proc/1/maps
    if($LASTEXITCODE -ne 0 -or ($maps -join "`n") -notmatch '/app/application\.jsa(?:\s|$)'){throw "Application CDS archive is not mapped: $application"}
    Write-Output "Verified mapped application CDS archive: $application"
}
$backendRoutes=@{'product-service'='8081/api/v1/products/1';'inventory-service'='8082/api/v1/inventory/1';'user-service'='8083/api/v1/users/1';'order-service'='8084/api/v1/orders/1'}
foreach($app in $backendRoutes.Keys){
    $pod=$backendPods|Where-Object {$_.metadata.labels.app -eq $app -and -not $_.metadata.deletionTimestamp -and
        @($_.status.conditions|Where-Object {$_.type -eq 'Ready' -and $_.status -eq 'True'}).Count -gt 0}|Select-Object -First 1
    if(-not $pod){throw "No ready backend for connection lifecycle check: $app"}
    $url='http://'+$pod.status.podIP+':'+$backendRoutes[$app]
    $connections=kubectl --context=minikube -n default exec deployment/api-gateway -- curl --silent --show-error --max-time 5 --http1.1 -o /dev/null -w '%{num_connects}\n' $url --next --silent --show-error --max-time 5 --http1.1 -o /dev/null -w '%{num_connects}\n' $url
    if($LASTEXITCODE -ne 0 -or ($connections -join "`n").Trim() -notmatch '^1\s+0$'){
        throw "Backend did not reuse a healthy HTTP connection: $app"
    }
}
Write-Output 'All four Tomcat backends reuse healthy HTTP connections. Client pools retire connections within 5 seconds, before the 10-second Pod drain ends.'
$cacheBefore = (kubectl --context=minikube exec deployment/redis -- redis-cli INFO stats) -join "`n"
1..6 | ForEach-Object { Get-ClusterJson 'http://api-gateway:8090/api/v1/products/1' | Out-Null }
$cacheAfter = (kubectl --context=minikube exec deployment/redis -- redis-cli INFO stats) -join "`n"
$beforeHits = [long]([regex]::Match($cacheBefore, 'keyspace_hits:(\d+)').Groups[1].Value)
$afterHits = [long]([regex]::Match($cacheAfter, 'keyspace_hits:(\d+)').Groups[1].Value)
if ($afterHits -le $beforeHits) { throw 'Shared Redis cache hits were not observed.' }
Write-Output "Redis cache hit increase: $($afterHits - $beforeHits)"
$pageCacheBefore=(kubectl --context=minikube exec deployment/redis -- redis-cli INFO stats) -join "`n"
1..3 | ForEach-Object {
    $cachedPage=Get-ClusterJson 'http://api-gateway:8090/api/v1/products/paged?page=0&size=20'
    if($cachedPage.content.Count -ne 20) { throw 'Cached product page contract failed.' }
}
$pageCacheAfter=(kubectl --context=minikube exec deployment/redis -- redis-cli INFO stats) -join "`n"
$pageBefore=[long]([regex]::Match($pageCacheBefore,'keyspace_hits:(\d+)').Groups[1].Value)
$pageAfter=[long]([regex]::Match($pageCacheAfter,'keyspace_hits:(\d+)').Groups[1].Value)
if($pageAfter-$pageBefore -lt 2) { throw 'Shared page-cache hits were not observed.' }
Write-Output "Redis product-page cache hit increase: $($pageAfter-$pageBefore)"
$monitoringReady=$false
for($attempt=0;$attempt -lt 18;$attempt++) {
    $podsBody=kubectl --context=minikube --request-timeout=10s get pods -o json
    if($LASTEXITCODE -ne 0){throw 'Cannot inspect live application Pods'}
    $livePods=@(($podsBody|ConvertFrom-Json).items | Where-Object {
        -not $_.metadata.deletionTimestamp -and $_.metadata.labels.app -in @('product-service','inventory-service','user-service','order-service','api-gateway') -and
        @($_.status.conditions|Where-Object {$_.type -eq 'Ready' -and $_.status -eq 'True'}).Count -gt 0
    } | ForEach-Object {$_.metadata.name})
    $targetsBody = kubectl --context=minikube --request-timeout=15s -n monitoring exec deployment/prometheus -- wget -qO- 'http://localhost:9090/api/v1/targets'
    if ($LASTEXITCODE -ne 0) { throw 'Could not inspect Prometheus targets.' }
    $targets = (($targetsBody -join "`n") | ConvertFrom-Json).data.activeTargets
    $applicationTargets=@($targets|Where-Object {$_.labels.job -eq 'applications' -and $_.labels.pod -in $livePods})
    $missing=@($livePods|Where-Object {$name=$_; @($applicationTargets|Where-Object {$_.labels.pod -eq $name -and $_.health -eq 'up'}).Count -eq 0})
    # Discovery retains terminated Pods briefly after a rolling update. Require
    # every current ready Pod to be scraped, rather than rejecting stale targets.
    if($livePods.Count -ge 10 -and $missing.Count -eq 0){$monitoringReady=$true;break}
    if($attempt -lt 17){Write-Output 'Waiting for current ready Pods to receive a Prometheus scrape';Start-Sleep -Seconds 5}
}
$targets | ForEach-Object { [PSCustomObject]@{Job=$_.labels.job; App=$_.labels.app; Pod=$_.labels.pod; Health=$_.health; Error=$_.lastError} } | Format-Table
if(-not $monitoringReady){throw 'Current ready application Pods were not all scraped within the bounded wait'}
if (@($targets | Where-Object { $_.labels.job -eq 'kubelet-resource' -and $_.health -eq 'up' }).Count -lt 1) {
    throw 'Container CPU/memory scraping is unavailable.'
}
kubectl --context=minikube get deployments,hpa
Write-Output 'Performance smoke verification passed.'
