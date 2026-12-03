$body=kubectl --context=minikube -n default --request-timeout=15s get configmap ecommerce-scaling-mode --ignore-not-found -o json
if($LASTEXITCODE -ne 0){throw 'Cannot read the selected scaling mode'}
if(-not ($body -join '').Trim()){return 'Both'}
$state=($body -join "`n")|ConvertFrom-Json
if($state.metadata.labels.'app.kubernetes.io/part-of' -ne 'ecommerce-autoscaling'){throw 'Unmanaged scaling mode ConfigMap'}
if($state.data.phase -ne 'Ready'){throw 'Scaling mode transition is incomplete; rerun Set-ScalingMode with the intended mode'}
if($state.data.mode -notin @('Hpa','Vpa','Both')){throw 'Invalid stored scaling mode'}
return $state.data.mode
