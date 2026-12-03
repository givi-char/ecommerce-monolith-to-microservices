param([string]$MySqlBin='C:\Program Files\MySQL\MySQL Server 8.0\bin',
      [ValidateSet('auto','ecommerce','ecommerce_product','ecommerce_inventory','ecommerce_user','ecommerce_order')][string]$DatabaseName='auto')
$ErrorActionPreference='Stop'
$root=Split-Path $PSScriptRoot -Parent
$backupDirectory=[IO.Path]::GetFullPath((Join-Path $root 'database/backups'))
if(-not $backupDirectory.StartsWith($root+[IO.Path]::DirectorySeparatorChar,[StringComparison]::OrdinalIgnoreCase)){throw 'Backup path outside workspace'}
New-Item -ItemType Directory -Force $backupDirectory | Out-Null
$identity=[Security.Principal.WindowsIdentity]::GetCurrent().User
$acl=New-Object Security.AccessControl.DirectorySecurity
$acl.SetOwner($identity);$acl.SetAccessRuleProtection($true,$false)
$acl.AddAccessRule((New-Object Security.AccessControl.FileSystemAccessRule($identity,'FullControl','ContainerInherit,ObjectInherit','None','Allow')))
Set-Acl -LiteralPath $backupDirectory -AclObject $acl
$stamp=Get-Date -Format yyyyMMddHHmmss
$dumpPath=Join-Path $backupDirectory "$DatabaseName-$stamp.sql"
$restoreDatabase='ecommerce_restorecheck_'+$stamp+'_'+[Guid]::NewGuid().ToString('N').Substring(0,8)
if($restoreDatabase -notmatch '^ecommerce_restorecheck_[0-9]{14}_[a-f0-9]{8}$'){throw 'Unexpected restore target'}
$created=$false;$verified=$false
Push-Location $root
try{
    & ./scripts/Ensure-DatabaseForward.ps1
    $encoded=kubectl --context=minikube get secret ecommerce-secrets -o jsonpath='{.data.db-password}'
    if($LASTEXITCODE -ne 0){throw 'Backup administration credential unavailable'}
    $env:MYSQL_PWD=[Text.Encoding]::UTF8.GetString([Convert]::FromBase64String($encoded))
    $client=Join-Path $MySqlBin 'mysql.exe'
    if($DatabaseName -eq 'auto'){
        $deployment=kubectl --context=minikube -n default get deployment product-service -o json
        if($LASTEXITCODE -ne 0){throw 'Cannot determine the active backup layout'}
        $activeName=(($deployment|ConvertFrom-Json).spec.template.spec.containers[0].env|Where-Object {$_.name -eq 'DB_NAME'}).value
        if($activeName -eq 'ecommerce_product'){
            foreach($service in @('product','inventory','user','order')){& $PSCommandPath -MySqlBin $MySqlBin -DatabaseName "ecommerce_$service"}
            return
        }
        $DatabaseName='ecommerce';$dumpPath=Join-Path $backupDirectory "$DatabaseName-$stamp.sql"
    }
    $count=& $client --host=127.0.0.1 --port=13306 --user=root --batch --skip-column-names --execute="SELECT COUNT(*) FROM information_schema.schemata WHERE schema_name='$restoreDatabase'"
    if($LASTEXITCODE -ne 0 -or [int]$count -ne 0){throw 'Temporary restore target is unavailable or already exists'}
    $objects=& $client --host=127.0.0.1 --port=13306 --user=root --batch --skip-column-names --execute="SELECT (SELECT COUNT(*) FROM information_schema.triggers WHERE trigger_schema='$DatabaseName')+(SELECT COUNT(*) FROM information_schema.events WHERE event_schema='$DatabaseName')"
    if($LASTEXITCODE -ne 0){throw 'Backup SQL object inspection failed'}
    if([int]$objects -ne 0){throw 'Active triggers/events need a safe isolated restore policy'}
    # Stored routines are retained and verified but never invoked by this check.
    # No triggers or scheduled events are allowed to execute during restoration.
    & (Join-Path $MySqlBin 'mysqldump.exe') --host=127.0.0.1 --port=13306 --user=root --single-transaction --routines --skip-triggers --skip-events --set-gtid-purged=OFF --column-statistics=0 --no-tablespaces --default-character-set=utf8mb4 "--result-file=$dumpPath" $DatabaseName
    if($LASTEXITCODE -ne 0){throw 'Database snapshot failed'}
    & $client --host=127.0.0.1 --port=13306 --user=root --execute="CREATE DATABASE $restoreDatabase CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci"
    if($LASTEXITCODE -ne 0){throw 'Temporary restore database creation failed'}
    $created=$true
    $info=New-Object Diagnostics.ProcessStartInfo
    $info.FileName=$client;$info.Arguments="--host=127.0.0.1 --port=13306 --user=root --default-character-set=utf8mb4 $restoreDatabase"
    $info.UseShellExecute=$false;$info.CreateNoWindow=$true;$info.RedirectStandardInput=$true;$info.RedirectStandardOutput=$true;$info.RedirectStandardError=$true
    $process=New-Object Diagnostics.Process;$process.StartInfo=$info;[void]$process.Start()
    $stdout=$process.StandardOutput.ReadToEndAsync();$stderr=$process.StandardError.ReadToEndAsync()
    $inputFile=[IO.File]::OpenRead($dumpPath)
    try{$inputFile.CopyTo($process.StandardInput.BaseStream)}finally{$inputFile.Dispose();$process.StandardInput.BaseStream.Close()}
    $process.WaitForExit();if($process.ExitCode -ne 0){throw 'Isolated restore failed'}
    $externalReferences=& $client --host=127.0.0.1 --port=13306 --user=root --batch --skip-column-names --execute="SELECT COUNT(*) FROM information_schema.key_column_usage WHERE table_schema='$restoreDatabase' AND referenced_table_schema IS NOT NULL AND referenced_table_schema<>'$restoreDatabase'"
    if($LASTEXITCODE -ne 0 -or [int]$externalReferences -ne 0){throw 'Restore contains an external database foreign key'}
    $tables=& $client --host=127.0.0.1 --port=13306 --user=root --batch --skip-column-names --execute="SELECT table_name FROM information_schema.tables WHERE table_schema='$DatabaseName' AND table_type='BASE TABLE' ORDER BY table_name"
    if($LASTEXITCODE -ne 0){throw 'Backup table enumeration failed'}
    foreach($table in $tables){if($table -notmatch '^[A-Za-z0-9_]+$'){throw 'Unexpected table name'}}
    $sourceSql='CHECKSUM TABLE '+(($tables|ForEach-Object{$DatabaseName+'.'+$_})-join ',')+' EXTENDED'
    $targetSql='CHECKSUM TABLE '+(($tables|ForEach-Object{$restoreDatabase+'.'+$_})-join ',')+' EXTENDED'
    $source=@(& $client --host=127.0.0.1 --port=13306 --user=root --batch --skip-column-names "--execute=$sourceSql")
    if($LASTEXITCODE -ne 0){throw 'Source verification failed'}
    $target=@(& $client --host=127.0.0.1 --port=13306 --user=root --batch --skip-column-names "--execute=$targetSql")
    if($LASTEXITCODE -ne 0){throw 'Restored data verification failed'}
    $normalized=@($target|ForEach-Object{$_ -replace ('^'+[regex]::Escape($restoreDatabase)+'\.'),($DatabaseName+'.')})
    if(Compare-Object $source $normalized){throw 'Restored checksums differ; repeat verification during an idle interval'}
    $routineProjection="SELECT routine_name,routine_type,COALESCE(SHA2(routine_definition,256),''),sql_data_access,security_type FROM information_schema.routines WHERE routine_schema="
    $sourceRoutines=@(& $client --host=127.0.0.1 --port=13306 --user=root --batch --skip-column-names "--execute=$routineProjection'$DatabaseName' ORDER BY routine_name")
    if($LASTEXITCODE -ne 0){throw 'Source routine verification failed'}
    $targetRoutines=@(& $client --host=127.0.0.1 --port=13306 --user=root --batch --skip-column-names "--execute=$routineProjection'$restoreDatabase' ORDER BY routine_name")
    if($LASTEXITCODE -ne 0){throw 'Restored routine verification failed'}
    if(Compare-Object $sourceRoutines $targetRoutines){throw 'Restored routine definitions differ'}
    $verified=$true
    @{createdUtc=[DateTime]::UtcNow.ToString('o');database=$DatabaseName;file=[IO.Path]::GetFileName($dumpPath);sha256=(Get-FileHash -LiteralPath $dumpPath -Algorithm SHA256).Hash;tables=$tables.Count;routines=$sourceRoutines.Count;restoreVerified=$true} |
        ConvertTo-Json | Set-Content -LiteralPath ($dumpPath+'.json') -Encoding UTF8
    Write-Output "Backup of $DatabaseName restored and verified against $($tables.Count) tables and $($sourceRoutines.Count) routines. Private files are in database/backups."
}finally{
    if($created){& $client --host=127.0.0.1 --port=13306 --user=root --execute="DROP DATABASE $restoreDatabase";if($LASTEXITCODE -ne 0){Write-Warning 'Temporary restore database cleanup failed'}}
    Remove-Item Env:MYSQL_PWD -ErrorAction SilentlyContinue
    Pop-Location
}
