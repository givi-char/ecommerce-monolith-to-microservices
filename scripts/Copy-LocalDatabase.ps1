param([string]$MySqlBin='C:\Program Files\MySQL\MySQL Server 8.0\bin')
$ErrorActionPreference='Stop'
Push-Location (Split-Path $PSScriptRoot -Parent)
$dumpPath=Join-Path (Get-Location) ('benchmarks/results/database-copy-'+(Get-Date -Format yyyyMMddHHmmss)+'.sql')
try {
    & ./scripts/Ensure-DatabaseForward.ps1
    $encoded=kubectl --context=minikube get secret ecommerce-secrets -o jsonpath='{.data.db-password}'
    if($LASTEXITCODE -ne 0) { throw 'Database credential unavailable' }
    $env:MYSQL_PWD=[Text.Encoding]::UTF8.GetString([Convert]::FromBase64String($encoded))
    $client=Join-Path $MySqlBin 'mysql.exe'
    $targetTables=& $client --host=127.0.0.1 --port=13306 --user=root --batch --skip-column-names --execute="SELECT COUNT(*) FROM information_schema.tables WHERE table_schema='ecommerce'"
    if($LASTEXITCODE -ne 0) { throw 'Cannot inspect destination database' }
    if([int]$targetTables -ne 0) { throw 'Destination is not empty. Refusing to overwrite an existing database.' }
    & (Join-Path $MySqlBin 'mysqldump.exe') --host=127.0.0.1 --port=3306 --user=root --single-transaction --routines --triggers --events --set-gtid-purged=OFF --column-statistics=0 --no-tablespaces --default-character-set=utf8mb4 "--result-file=$dumpPath" ecommerce
    if($LASTEXITCODE -ne 0) { throw 'Source snapshot failed' }
    $info=New-Object Diagnostics.ProcessStartInfo
    $info.FileName=$client
    $info.Arguments='--host=127.0.0.1 --port=13306 --user=root --default-character-set=utf8mb4 ecommerce'
    $info.UseShellExecute=$false
    $info.CreateNoWindow=$true
    $info.RedirectStandardInput=$true
    $info.RedirectStandardOutput=$true
    $info.RedirectStandardError=$true
    $import=New-Object Diagnostics.Process
    $import.StartInfo=$info
    [void]$import.Start()
    $stdout=$import.StandardOutput.ReadToEndAsync()
    $stderr=$import.StandardError.ReadToEndAsync()
    $inputFile=[IO.File]::OpenRead($dumpPath)
    try { $inputFile.CopyTo($import.StandardInput.BaseStream) } finally { $inputFile.Dispose();$import.StandardInput.BaseStream.Close() }
    $import.WaitForExit()
    if($import.ExitCode -ne 0) { throw ('Snapshot import failed: '+$stderr.Result) }
    $tables=& $client --host=127.0.0.1 --port=3306 --user=root --batch --skip-column-names --execute="SELECT table_name FROM information_schema.tables WHERE table_schema='ecommerce' AND table_type='BASE TABLE' ORDER BY table_name"
    if($LASTEXITCODE -ne 0) { throw 'Source table enumeration failed' }
    $qualified=@($tables | ForEach-Object { if($_ -notmatch '^[A-Za-z0-9_]+$') { throw 'Unexpected table name' }; 'ecommerce.'+$_ })
    $checksumSql='CHECKSUM TABLE '+($qualified -join ',')+' EXTENDED'
    $source=@(& $client --host=127.0.0.1 --port=3306 --user=root --batch --skip-column-names "--execute=$checksumSql")
    if($LASTEXITCODE -ne 0) { throw 'Source checksums failed' }
    $destination=@(& $client --host=127.0.0.1 --port=13306 --user=root --batch --skip-column-names "--execute=$checksumSql")
    if($LASTEXITCODE -ne 0) { throw 'Destination checksums failed' }
    if(Compare-Object $source $destination) { throw 'Source/destination checksums differ; application configuration has not been switched.' }
    Write-Output "Verified matching checksums for $($tables.Count) copied tables. Original Windows database remains intact."
} finally {
    Remove-Item Env:MYSQL_PWD -ErrorAction SilentlyContinue
    if(Test-Path -LiteralPath $dumpPath) { Remove-Item -LiteralPath $dumpPath }
    Pop-Location
}
