$ErrorActionPreference='Stop'
Push-Location (Split-Path $PSScriptRoot -Parent)
try {
    node benchmarks/failover-native.mjs
    $testExit=$LASTEXITCODE
    # Leave both deployments recovered even if a client request failed the test.
    foreach($app in @('product-service','api-gateway')) {
        kubectl --context=minikube -n default rollout status "deployment/$app" --timeout=180s
        if($LASTEXITCODE -ne 0) { throw "Deployment has not recovered: $app" }
    }
    if($testExit -ne 0) { throw 'Failover test failed; raw evidence and FAILOVER_RESULTS.md are retained.' }
} finally { Pop-Location }
