param([switch]$SkipBuild, [switch]$CopyLegacyDatabase, [ValidateRange(0,64)][int]$NodeCpus=0)
$ErrorActionPreference = 'Stop'
$repository = Split-Path $PSScriptRoot -Parent
Push-Location $repository
try {
    if($NodeCpus -gt 0) { & ./scripts/Set-LocalNodeCpu.ps1 -Cpus $NodeCpus }
    kubectl --context=minikube get nodes
    if ($LASTEXITCODE -ne 0) { throw 'Start Docker and Minikube before deployment.' }
    foreach ($service in @('product-service','inventory-service','user-service','order-service','api-gateway')) {
        $manifest = Get-Content "k8s/$service.yaml" -Raw
        $appImage = [regex]::Match($manifest, 'image:\s+(ecommerce-[^\s]+)').Groups[1].Value
        if (-not $appImage) { throw "Application image missing in manifest: $service" }
        if (-not $SkipBuild) {
            & .\mvnw.cmd -B -ntp -f "services/$service/pom.xml" verify
            if ($LASTEXITCODE -ne 0) { throw "Verification failed: $service" }
            docker build -f scripts/Dockerfile.runtime --build-arg "JAR_FILE=target/$service-0.0.1-SNAPSHOT.jar" -t $appImage "services/$service"
            if ($LASTEXITCODE -ne 0) { throw "Image build failed: $service" }
        }
        minikube image load $appImage
        if ($LASTEXITCODE -ne 0) { throw "Image load failed: $service" }
    }
    # Docker Desktop can reach registries even when the Minikube container cannot.
    foreach ($image in @('mysql:8.0.46','redis:8.2-alpine','prom/prometheus:v3.5.0','grafana/grafana:12.1.0')) {
        docker pull $image
        if ($LASTEXITCODE -ne 0) { throw "Infrastructure image pull failed: $image" }
        minikube image load $image
        if ($LASTEXITCODE -ne 0) { throw "Infrastructure image load failed: $image" }
    }
    minikube addons enable metrics-server
    if ($LASTEXITCODE -ne 0) { throw 'Could not enable Metrics Server.' }
    & ./scripts/Configure-AutoscalingMetrics.ps1
    & ./scripts/Configure-FastHpaController.ps1
    kubectl --context=minikube apply -f k8s/mysql.yaml
    if ($LASTEXITCODE -ne 0) { throw 'MySQL deployment failed.' }
    kubectl --context=minikube rollout status statefulset/mysql --timeout=300s
    if ($LASTEXITCODE -ne 0) { throw 'MySQL is not ready.' }
    if ($CopyLegacyDatabase) { & ./scripts/Copy-LocalDatabase.ps1 }
    & ./scripts/Ensure-InternalServiceKey.ps1
    & ./scripts/Apply-LoadSchema.ps1
    & ./scripts/Ensure-ServiceDatabaseUsers.ps1
    kubectl --context=minikube apply -f k8s/redis.yaml
    if ($LASTEXITCODE -ne 0) { throw 'Redis deployment failed.' }
    # Authentication must be ready before dependent services; roll sequentially.
    foreach ($service in @('user-service','order-service','inventory-service','product-service','api-gateway')) {
        $previousImage=kubectl --context=minikube get deployment $service --ignore-not-found -o jsonpath='{.spec.template.spec.containers[0].image}'
        $desiredImage=[regex]::Match((Get-Content "k8s/$service.yaml" -Raw),'image:\s+(ecommerce-[^\s]+)').Groups[1].Value
        kubectl --context=minikube apply -f "k8s/$service.yaml"
        if ($LASTEXITCODE -ne 0) { throw "Deployment failed: $service" }
        if (-not $SkipBuild -and $previousImage -eq $desiredImage) {
            kubectl --context=minikube rollout restart "deployment/$service"
            if ($LASTEXITCODE -ne 0) { throw "Restart failed: $service" }
        }
        kubectl --context=minikube rollout status "deployment/$service" --timeout=360s
        if ($LASTEXITCODE -ne 0) { throw "Rollout incomplete: $service" }
        kubectl --context=minikube apply -f "k8s/$service-hpa.yaml"
        if ($LASTEXITCODE -ne 0) { throw "HPA deployment failed: $service" }
    }
    kubectl --context=minikube apply -f k8s/application-disruption-budgets.yaml
    if ($LASTEXITCODE -ne 0) { throw 'Application disruption budget deployment failed.' }
    kubectl --context=minikube create namespace monitoring --dry-run=client -o yaml | kubectl --context=minikube apply -f -
    if ($LASTEXITCODE -ne 0) { throw 'Monitoring namespace creation failed.' }
    kubectl --context=minikube apply -f monitoring/
    if ($LASTEXITCODE -ne 0) { throw 'Monitoring deployment failed.' }
    foreach ($service in @('redis','product-service','inventory-service','user-service','order-service','api-gateway')) {
        kubectl --context=minikube rollout status "deployment/$service" --timeout=360s
        if ($LASTEXITCODE -ne 0) { throw "Rollout incomplete: $service. Inspect Pod logs and events." }
    }
    foreach ($service in @('prometheus','grafana')) {
        kubectl --context=minikube -n monitoring rollout status "deployment/$service" --timeout=180s
        if ($LASTEXITCODE -ne 0) { throw "Monitoring rollout incomplete: $service" }
    }
    kubectl --context=minikube get hpa
} finally { Pop-Location }
