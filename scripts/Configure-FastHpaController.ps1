$ErrorActionPreference='Stop'
$manifest='/etc/kubernetes/manifests/kube-controller-manager.yaml'
$body=docker exec minikube cat $manifest
if($LASTEXITCODE -ne 0) { throw 'Cannot inspect the local controller-manager manifest.' }
$original=($body -join "`n")+"`n"
if($original -notmatch '(?m)^  name: kube-controller-manager$') { throw 'Unexpected controller manifest; no changes made.' }
$updated=$original
if($updated -match '--horizontal-pod-autoscaler-sync-period=') {
    $updated=[regex]::Replace($updated,'--horizontal-pod-autoscaler-sync-period=\S+','--horizontal-pod-autoscaler-sync-period=5s')
} else {
    $updated=[regex]::Replace($updated,'(?m)^([ \t]*)- kube-controller-manager$',('$0'+"`n"+'$1- --horizontal-pod-autoscaler-sync-period=5s'))
}
$cpuPattern='(?m)^([ \t]+cpu:)[ \t]+\S+[ \t]*$'
if([regex]::Matches($updated,$cpuPattern).Count -ne 1) { throw 'Unexpected controller CPU configuration; no changes made.' }
$updated=[regex]::Replace($updated,$cpuPattern,'$1 500m')
if($updated -eq $original) { Write-Output 'HPA controller already uses a 5s sync period and 500m CPU reservation.'; return }
$directory=Join-Path (Split-Path $PSScriptRoot -Parent) 'benchmarks/results'
New-Item -ItemType Directory -Force $directory | Out-Null
$backup=Join-Path $directory 'controller-manager-before-fast.yaml'
$replacement=Join-Path $directory 'controller-manager-fast.yaml'
[IO.File]::WriteAllText($backup,$original,[Text.UTF8Encoding]::new($false))
[IO.File]::WriteAllText($replacement,$updated,[Text.UTF8Encoding]::new($false))
try {
    Get-Content -LiteralPath $replacement -Raw | docker exec -i minikube tee /tmp/ecommerce-controller-manager.yaml | Out-Null
    if($LASTEXITCODE -ne 0) { throw 'Cannot stage controller configuration.' }
    docker exec minikube mv /tmp/ecommerce-controller-manager.yaml $manifest
    if($LASTEXITCODE -ne 0) { throw 'Cannot activate controller configuration.' }
    $ready=$false
    for($attempt=0;$attempt -lt 60;$attempt++) {
        $json=kubectl --context=minikube --request-timeout=5s -n kube-system get pods -l component=kube-controller-manager -o json
        if($LASTEXITCODE -eq 0) {
            $pods=($json | ConvertFrom-Json).items
            foreach($pod in $pods) {
                if($pod.spec.containers[0].command -contains '--horizontal-pod-autoscaler-sync-period=5s' -and
                    @($pod.status.conditions | Where-Object {$_.type -eq 'Ready' -and $_.status -eq 'True'}).Count -gt 0) { $ready=$true }
            }
        }
        if($ready) { break }
        Start-Sleep -Seconds 2
    }
    if(-not $ready) { throw 'Updated controller did not become ready.' }
} catch {
    Get-Content -LiteralPath $backup -Raw | docker exec -i minikube tee /tmp/ecommerce-controller-manager-rollback.yaml | Out-Null
    if($LASTEXITCODE -eq 0) { docker exec minikube mv /tmp/ecommerce-controller-manager-rollback.yaml $manifest }
    throw "Controller update failed; original manifest restoration attempted. $_"
}
Write-Output 'Verified running HPA controller with 5s sync period and 500m CPU reservation.'
