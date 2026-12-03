$ErrorActionPreference='Stop'
# Minikube's addon manager reconciles this file. Patching only the Deployment
# would be reverted. Reapply this project setting after enabling the addon.
$manifest='/etc/kubernetes/addons/metrics-server-deployment.yaml'
$content=docker exec minikube cat $manifest
if($LASTEXITCODE -ne 0) { throw 'Cannot read the local Minikube metrics-server addon manifest.' }
if(($content -join "`n") -notmatch '--metric-resolution=(60s|15s)') {
    throw 'Unexpected metrics-server resolution; inspect the addon before changing it.'
}
$liveBody=kubectl --context=minikube -n kube-system get deployment metrics-server -o json
if($LASTEXITCODE -ne 0) { throw 'Cannot inspect metrics-server.' }
$live=$liveBody | ConvertFrom-Json
$container=$live.spec.template.spec.containers | Where-Object name -eq 'metrics-server'
$container.args=@($container.args | Where-Object { $_ -notmatch '^--(metric-resolution|kubelet-request-timeout)=' }) + @('--metric-resolution=15s','--kubelet-request-timeout=12s')
$container.resources.requests.cpu='300m'
$container.resources | Add-Member -NotePropertyName limits -NotePropertyValue ([pscustomobject]@{cpu='1000m';memory='256Mi'}) -Force
$container.readinessProbe | Add-Member -NotePropertyName timeoutSeconds -NotePropertyValue 5 -Force
$container.livenessProbe | Add-Member -NotePropertyName timeoutSeconds -NotePropertyValue 5 -Force
$updated=[ordered]@{apiVersion='apps/v1';kind='Deployment';metadata=[ordered]@{
    name='metrics-server';namespace='kube-system';labels=$live.metadata.labels};spec=$live.spec} | ConvertTo-Json -Depth 50
$repository=Split-Path $PSScriptRoot -Parent
$resultDirectory=Join-Path $repository 'benchmarks/results'
New-Item -ItemType Directory -Force $resultDirectory | Out-Null
$localManifest=Join-Path $resultDirectory 'metrics-server-deployment.yaml'
[IO.File]::WriteAllText($localManifest,$updated,[Text.UTF8Encoding]::new($false))
# JSON is valid YAML. Replace the reconciled addon source atomically, keeping
# the temporary file outside the addon directory.
Get-Content -LiteralPath $localManifest -Raw | docker exec -i minikube tee /tmp/ecommerce-metrics-server.yaml | Out-Null
if($LASTEXITCODE -ne 0) { throw 'Cannot stage the metrics-server addon manifest.' }
docker exec minikube mv /tmp/ecommerce-metrics-server.yaml $manifest
if($LASTEXITCODE -ne 0) { throw 'Cannot update the metrics-server addon manifest.' }
kubectl --context=minikube -n kube-system apply -f $localManifest
if($LASTEXITCODE -ne 0) { throw 'Cannot apply metrics-server resolution.' }
kubectl --context=minikube -n kube-system rollout status deployment/metrics-server --timeout=180s
if($LASTEXITCODE -ne 0) { throw 'Metrics-server rollout failed.' }
$argsText=kubectl --context=minikube -n kube-system get deployment metrics-server -o jsonpath='{.spec.template.spec.containers[0].args}'
if($LASTEXITCODE -ne 0 -or $argsText -notmatch '--metric-resolution=15s') { throw '15-second resolution was not retained.' }
Write-Output 'Metrics-server: 15s sampling, 12s kubelet timeout, 300m CPU reservation and 5s health probe timeouts.'
