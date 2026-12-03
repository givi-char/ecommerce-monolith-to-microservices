param()
$ErrorActionPreference='Stop'
$repository=Split-Path (Split-Path $PSScriptRoot -Parent) -Parent
Push-Location $repository
try {
    $probes=@(
        @{Module='user-service';Report='com.givi.ecommerce.userservice.UserQueryTests';Source='JwtIdentityProbe';Log='verified-jwt-identity.log'},
        @{Module='inventory-service';Report='com.givi.ecommerce.inventoryservice.InventoryOperationTests';Source='InventoryOverflowProbe';Log='verified-inventory-overflow.log'},
        @{Module='order-service';Report='com.givi.ecommerce.orderservice.OrderQueryTests';Source='OrderInputProbe';Log='verified-order-input.log'}
    )
    foreach($probe in $probes) {
        $reportPath="services/$($probe.Module)/target/surefire-reports/TEST-$($probe.Report).xml"
        if(-not (Test-Path -LiteralPath $reportPath)) { throw "Run Maven verify for $($probe.Module) first." }
        [xml]$report=Get-Content -LiteralPath $reportPath
        $classpath=($report.testsuite.properties.property | Where-Object {$_.name -eq 'java.class.path'}).value
        if(-not $classpath) { throw "Test classpath missing: $reportPath" }
        & java --class-path $classpath "benchmarks/review/$($probe.Source).java" *> "benchmarks/results/$($probe.Log)"
        if($LASTEXITCODE -ne 0) { throw "Remediation verification failed; inspect $($probe.Log)." }
        Get-Content -LiteralPath "benchmarks/results/$($probe.Log)"
    }
} finally { Pop-Location }
