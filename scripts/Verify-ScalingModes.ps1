param([ValidateSet('Hpa','Vpa','Both')][string]$StartAt='Hpa')
$ErrorActionPreference='Stop'
$root=Split-Path $PSScriptRoot -Parent
$stamp=Get-Date -Format yyyyMMddHHmmss
$path=Join-Path $root "benchmarks/results/scaling-modes-$stamp.json"
$result=[ordered]@{startedUtc=[DateTime]::UtcNow.ToString('o');passed=$false;modes=@();restoreMode='Both';restored=$false}
$sequence=switch($StartAt){'Vpa'{@('Vpa','Both')};'Both'{@('Both')};default{@('Hpa','Vpa','Both')}}
$result.requestedModes=@($sequence)
Push-Location $root
try{
    foreach($mode in $sequence){
        $entry=[ordered]@{mode=$mode;passed=$false;startedUtc=[DateTime]::UtcNow.ToString('o')}
        $result.modes+=,$entry
        Write-Output "Checking scaling mode: $mode"
        & ./scripts/Set-ScalingMode.ps1 -Mode $mode
        & ./scripts/Verify-Performance.ps1
        $entry.policyAndHttpSmoke=$true
        if($mode -ne 'Vpa'){
            & ./scripts/Verify-HorizontalAutoscaling.ps1
            $entry.horizontalProof=(Get-ChildItem benchmarks/results/hpa-automatic-*.json|Sort-Object LastWriteTime -Descending|Select-Object -First 1).Name
        }
        if($mode -eq 'Hpa'){
            $body=kubectl --context=minikube -n default get pods -l app=api-gateway -o json
            if($LASTEXITCODE -ne 0){throw 'Cannot inspect disabled VPA admission'}
            $pod=(($body -join "`n")|ConvertFrom-Json).items|Where-Object {-not $_.metadata.deletionTimestamp}|Select-Object -First 1
            $spec=$pod.spec|ConvertTo-Json -Depth 35|ConvertFrom-Json
            $spec.PSObject.Properties.Remove('nodeName')
            $spec.containers[0].resources.requests.memory='96Mi';$spec.containers[0].resources.limits.memory='256Mi'
            $dry=@{apiVersion='v1';kind='Pod';metadata=@{name="scaling-off-admission-$stamp";namespace='default';labels=$pod.metadata.labels;ownerReferences=$pod.metadata.ownerReferences};spec=$spec}
            $body=$dry|ConvertTo-Json -Depth 40|kubectl --context=minikube -n default create --dry-run=server -f - -o json
            if($LASTEXITCODE -ne 0){throw 'Disabled VPA admission dry-run failed'}
            $resources=(($body -join "`n")|ConvertFrom-Json).spec.containers[0].resources
            if($resources.requests.memory -ne '96Mi' -or $resources.limits.memory -ne '256Mi'){throw 'VPA still mutates memory in HPA-only mode'}
            $entry.vpaPolicyRemovalVerified=$true
        }
        if($mode -ne 'Hpa'){
            & ./scripts/Verify-VerticalAutoscaling.ps1 -Mode $mode
            $entry.verticalProof=(Get-ChildItem benchmarks/results/vpa-automatic-*.json|Sort-Object LastWriteTime -Descending|Select-Object -First 1).Name
        }
        & ./scripts/Verify-ScalingMode.ps1 -Mode $mode
        $entry.passed=$true;$entry.finishedUtc=[DateTime]::UtcNow.ToString('o')
        $result|ConvertTo-Json -Depth 25|Set-Content -LiteralPath $path -Encoding UTF8
    }
    $result.passed=$true
}catch{$result.error=$_.Exception.Message;throw}
finally{
    try{& ./scripts/Set-ScalingMode.ps1 -Mode Both;$result.restored=$true}
    catch{$result.passed=$false;$result.restoreError=$_.Exception.Message;Write-Warning "Restore Both mode failed: $_"}
    $result.finishedUtc=[DateTime]::UtcNow.ToString('o')
    $result|ConvertTo-Json -Depth 25|Set-Content -LiteralPath $path -Encoding UTF8
    Write-Output $path;Pop-Location
}
if(-not $result.passed){throw 'Three-mode verification failed; inspect the saved result'}
