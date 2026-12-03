$ErrorActionPreference='Stop'
$root=Split-Path $PSScriptRoot -Parent
$version='1.6.0'
$owner='ecommerce-autoscaling'
function Invoke-VpaKube([string[]]$Arguments) {
    & kubectl --context=minikube --namespace=default @Arguments
    if($LASTEXITCODE -ne 0){throw "VPA Kubernetes operation failed: $($Arguments[0])"}
}
function Read-VpaKube([string[]]$Arguments) {
    $body=& kubectl --context=minikube --namespace=default --request-timeout=15s @Arguments -o json
    if($LASTEXITCODE -ne 0){throw 'Cannot inspect VPA installation prerequisites'}
    if($body){return (($body -join "`n")|ConvertFrom-Json)}
    return $null
}
foreach($app in @('product-service','inventory-service','user-service','order-service','api-gateway')){
    $hpaBody=& kubectl --context=minikube --namespace=default --request-timeout=15s apply --dry-run=server -f (Join-Path $root "k8s/$app-hpa.yaml") -o json
    if($LASTEXITCODE -ne 0){throw "HPA preflight validation failed: $app"}
    $hpa=$hpaBody|ConvertFrom-Json
    $expectedMaxReplicas=if($app -in @('product-service','api-gateway')){5}else{3}
    $expectedMinReplicas=2
    if(@($hpa.spec.metrics).Count -ne 1 -or $hpa.spec.metrics[0].type -ne 'Resource' -or $hpa.spec.metrics[0].resource.name -ne 'cpu' -or
       $hpa.spec.minReplicas -ne $expectedMinReplicas -or $hpa.spec.maxReplicas -ne $expectedMaxReplicas){throw "HPA must remain CPU-only with the application replica bounds before enabling memory VPA: $app"}
}
$nodes=Read-VpaKube @('get','nodes')
if(@($nodes.items|Where-Object {$_.status.nodeInfo.kubeletVersion -notmatch '^v1\.(3[3-9]|[4-9][0-9])\.'}).Count -gt 0){throw 'In-place VPA requires Kubernetes 1.33 or later'}
foreach($name in @('vpa-recommender','vpa-updater','vpa-admission-controller')){
    $existing=Read-VpaKube @('-n','kube-system','get','deployment',$name,'--ignore-not-found')
    if($existing -and $existing.metadata.labels.'app.kubernetes.io/part-of' -ne $owner){throw "Unmanaged VPA controller exists: $name; no replacement performed"}
}
$existing=Read-VpaKube @('get','crd','verticalpodautoscalers.autoscaling.k8s.io','--ignore-not-found')
if($existing -and $existing.metadata.labels.'app.kubernetes.io/part-of' -ne $owner){throw 'An unmanaged VPA CRD exists; installation requires compatibility review'}
$directory=Join-Path $root "k8s/vpa/upstream/$version"
New-Item -ItemType Directory -Force $directory|Out-Null
$origin="https://raw.githubusercontent.com/kubernetes/autoscaler/vertical-pod-autoscaler-$version/vertical-pod-autoscaler/deploy"
foreach($file in @('vpa-v1-crd-gen.yaml','vpa-rbac.yaml')){
    $path=Join-Path $directory $file
    if(-not(Test-Path -LiteralPath $path)){
        Invoke-WebRequest -UseBasicParsing -Uri "$origin/$file" -OutFile $path
    }
}
# Isolate upstream RBAC names from generic system:* roles used by other addons.
$rbac=[IO.File]::ReadAllText((Join-Path $directory 'vpa-rbac.yaml')).Replace('name: system:','name: ecommerce-vpa:')
$rbacPath=Join-Path $directory 'ecommerce-vpa-rbac.yaml'
[IO.File]::WriteAllText($rbacPath,$rbac,[Text.UTF8Encoding]::new($false))
Invoke-VpaKube @('apply','--server-side','--field-manager=ecommerce-vpa','-f',(Join-Path $directory 'vpa-v1-crd-gen.yaml'))
Invoke-VpaKube @('wait','--for=condition=Established','crd/verticalpodautoscalers.autoscaling.k8s.io','--timeout=90s')
Invoke-VpaKube @('label','crd','verticalpodautoscalers.autoscaling.k8s.io','verticalpodautoscalercheckpoints.autoscaling.k8s.io',"app.kubernetes.io/part-of=$owner",'--overwrite')
Invoke-VpaKube @('apply','--field-manager=ecommerce-vpa','-f',$rbacPath)

$secret=Read-VpaKube @('-n','kube-system','get','secret','ecommerce-vpa-tls','--ignore-not-found')
if($secret -and $secret.metadata.labels.'app.kubernetes.io/part-of' -ne $owner){throw 'Unmanaged VPA TLS secret; refusing replacement'}
if(-not $secret){
    $openssl='C:\Program Files\Git\usr\bin\openssl.exe'
    if(-not(Test-Path -LiteralPath $openssl)){throw 'OpenSSL from Git for Windows is required for VPA webhook certificates'}
    # The existing private backup directory is ignored and restricted to its owner.
    $private=Join-Path $root 'database/backups/vpa-tls'
    New-Item -ItemType Directory -Force $private|Out-Null
    $identity=[Security.Principal.WindowsIdentity]::GetCurrent().User
    $acl=New-Object Security.AccessControl.DirectorySecurity
    $acl.SetOwner($identity);$acl.SetAccessRuleProtection($true,$false)
    $acl.AddAccessRule((New-Object Security.AccessControl.FileSystemAccessRule($identity,'FullControl','ContainerInherit,ObjectInherit','None','Allow')))
    Set-Acl -LiteralPath $private -AclObject $acl
    @'
[req]
distinguished_name=dn
prompt=no
[dn]
CN=ecommerce-vpa-ca
[ca_ext]
basicConstraints=critical,CA:TRUE
keyUsage=critical,keyCertSign,cRLSign
'@ | Set-Content (Join-Path $private 'ca.conf') -Encoding ASCII
    @'
[req]
distinguished_name=dn
prompt=no
req_extensions=v3_req
[dn]
CN=vpa-webhook.kube-system.svc
[v3_req]
basicConstraints=CA:FALSE
keyUsage=digitalSignature,keyEncipherment
extendedKeyUsage=serverAuth
subjectAltName=@names
[names]
DNS.1=vpa-webhook.kube-system.svc
DNS.2=vpa-webhook.kube-system.svc.cluster.local
'@ | Set-Content (Join-Path $private 'server.conf') -Encoding ASCII
    & $openssl genrsa -out (Join-Path $private 'caKey.pem') 2048
    if($LASTEXITCODE -ne 0){throw 'VPA CA key generation failed'}
    & $openssl req -x509 -new -nodes -key (Join-Path $private 'caKey.pem') -days 1825 -sha256 -out (Join-Path $private 'caCert.pem') -config (Join-Path $private 'ca.conf') -extensions ca_ext
    if($LASTEXITCODE -ne 0){throw 'VPA CA certificate generation failed'}
    & $openssl genrsa -out (Join-Path $private 'serverKey.pem') 2048
    if($LASTEXITCODE -ne 0){throw 'VPA server key generation failed'}
    & $openssl req -new -key (Join-Path $private 'serverKey.pem') -out (Join-Path $private 'server.csr') -config (Join-Path $private 'server.conf')
    if($LASTEXITCODE -ne 0){throw 'VPA CSR generation failed'}
    & $openssl x509 -req -in (Join-Path $private 'server.csr') -CA (Join-Path $private 'caCert.pem') -CAkey (Join-Path $private 'caKey.pem') -CAcreateserial -out (Join-Path $private 'serverCert.pem') -days 365 -sha256 -extfile (Join-Path $private 'server.conf') -extensions v3_req
    if($LASTEXITCODE -ne 0){throw 'VPA server certificate generation failed'}
    $fields=@('caKey.pem','caCert.pem','serverKey.pem','serverCert.pem')|ForEach-Object {"--from-file=$_="+(Join-Path $private $_)}
    $secretBody=& kubectl --context=minikube -n kube-system create secret generic ecommerce-vpa-tls @fields --dry-run=client -o json
    if($LASTEXITCODE -ne 0){throw 'Cannot stage VPA TLS secret'}
    $secret=$secretBody|ConvertFrom-Json
    $secret.metadata|Add-Member -NotePropertyName labels -NotePropertyValue @{'app.kubernetes.io/part-of'=$owner} -Force
    $secret|ConvertTo-Json -Depth 20|kubectl --context=minikube apply -f -
    if($LASTEXITCODE -ne 0){throw 'Cannot install VPA TLS secret'}
}
$cert=New-Object Security.Cryptography.X509Certificates.X509Certificate2 -ArgumentList (,[Convert]::FromBase64String($secret.data.'serverCert.pem'))
if($cert.NotAfter.ToUniversalTime() -lt [DateTime]::UtcNow.AddDays(7)){throw 'VPA webhook certificate needs renewal before automatic scaling is enabled'}

$localImages=@(& docker image ls --format '{{.Repository}}:{{.Tag}}')
if($LASTEXITCODE -ne 0){throw 'Docker image inventory unavailable'}
$nodeImages=@(& minikube image ls)
if($LASTEXITCODE -ne 0){throw 'Minikube image inventory unavailable'}
foreach($component in @('recommender','updater','admission-controller')){
    $image="registry.k8s.io/autoscaling/vpa-${component}:$version"
    if($image -notin $nodeImages){
        if($image -notin $localImages){& docker pull $image;if($LASTEXITCODE -ne 0){throw "VPA image download failed: $component"}}
        & minikube image load $image
        if($LASTEXITCODE -ne 0){throw "VPA image import failed: $component"}
    }
}
Invoke-VpaKube @('apply','-f',(Join-Path $root 'k8s/vpa/controllers.yaml'))
foreach($name in @('vpa-recommender','vpa-updater','vpa-admission-controller')){
    Invoke-VpaKube @('-n','kube-system','rollout','status',"deployment/$name",'--timeout=240s')
}
# Register only this project's labelled Pods in default. A failed webhook must
# not block HPA from creating an application replica.
$webhook=@{
    apiVersion='admissionregistration.k8s.io/v1';kind='MutatingWebhookConfiguration'
    metadata=@{name='ecommerce-vpa-webhook';labels=@{'app.kubernetes.io/part-of'=$owner}}
    webhooks=@(@{name='vpa.ecommerce.local';admissionReviewVersions=@('v1');sideEffects='None';failurePolicy='Ignore';timeoutSeconds=3
        matchPolicy='Equivalent';reinvocationPolicy='Never'
        namespaceSelector=@{matchLabels=@{'kubernetes.io/metadata.name'='default'}}
        objectSelector=@{matchLabels=@{'ecommerce.local/vertical-scaling'='enabled'}}
        clientConfig=@{caBundle=$secret.data.'caCert.pem';service=@{namespace='kube-system';name='vpa-webhook';path='/';port=443}}
        rules=@(@{apiGroups=@('');apiVersions=@('v1');operations=@('CREATE');resources=@('pods');scope='Namespaced'})})
}
$webhook|ConvertTo-Json -Depth 20|kubectl --context=minikube apply -f -
if($LASTEXITCODE -ne 0){throw 'VPA webhook registration failed'}
Invoke-VpaKube @('apply','-f',(Join-Path $root 'k8s/application-disruption-budgets.yaml'))
Invoke-VpaKube @('apply','--dry-run=server','-f',(Join-Path $root 'k8s/vpa/application-vpas.yaml'))
Invoke-VpaKube @('apply','-f',(Join-Path $root 'k8s/vpa/application-vpas.yaml'))
foreach($app in @('user-service','order-service','inventory-service','product-service','api-gateway')){
    Invoke-VpaKube @('apply','-f',(Join-Path $root "k8s/$app-hpa.yaml"))
    Invoke-VpaKube @('apply','-f',(Join-Path $root "k8s/$app.yaml"))
    Invoke-VpaKube @('rollout','status',"deployment/$app",'--timeout=240s')
}
Invoke-VpaKube @('get','vpa,hpa')
& (Join-Path $root 'scripts/Set-ScalingMode.ps1') -Mode Both
Write-Output 'Automatic memory-only VPA is configured; CPU HPA remains min 2 / max 4. Run the automatic resize verification next.'
