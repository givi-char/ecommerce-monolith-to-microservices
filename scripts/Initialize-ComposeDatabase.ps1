param([string]$MySqlBin='C:\Program Files\MySQL\MySQL Server 8.0\bin')
$ErrorActionPreference='Stop'
$root=Split-Path $PSScriptRoot -Parent
$backupDirectory=Join-Path $root 'database/backups'
$dumpPath=Join-Path $backupDirectory ('compose-snapshot-'+(Get-Date -Format yyyyMMddHHmmss)+'.sql')
$dotenv=Join-Path $root '.env'
if(-not(Test-Path -LiteralPath $dotenv)){throw 'Configure the local root DB_PASSWORD and JWT secrets in .env first.'}
$contents=[IO.File]::ReadAllText($dotenv)
function Read-Setting([string]$name){
    $match=[regex]::Match($contents,'(?m)^'+[regex]::Escape($name)+'=([^\r\n]*)')
    if(-not $match.Success){return $null}
    $value=$match.Groups[1].Value.Trim()
    if($value.Length -ge 2 -and (($value.StartsWith('"') -and $value.EndsWith('"')) -or ($value.StartsWith("'") -and $value.EndsWith("'")))){$value=$value.Substring(1,$value.Length-2)}
    return $value
}
function Write-Setting([string]$name,[string]$value){
    $pattern='(?m)^'+[regex]::Escape($name)+'=[^\r\n]*'
    if([regex]::IsMatch($script:contents,$pattern)){$script:contents=[regex]::Replace($script:contents,$pattern,($name+'='+$value))}
    else{$script:contents=$script:contents.TrimEnd()+"`r`n$name=$value`r`n"}
}
function Random-Key{
    $bytes=New-Object byte[] 48;$rng=[Security.Cryptography.RandomNumberGenerator]::Create()
    try{$rng.GetBytes($bytes)}finally{$rng.Dispose()};return [Convert]::ToBase64String($bytes)
}
Push-Location $root
try{
    $running=@(docker compose ps --services --status running | Where-Object { -not [string]::IsNullOrWhiteSpace($_) })
    if($LASTEXITCODE -ne 0){throw 'Cannot inspect the root Compose stack'}
    if($running.Count -gt 0){throw 'Stop the root Compose stack before migrating its databases; the Minikube stack is independent'}
    New-Item -ItemType Directory -Force $backupDirectory|Out-Null
    $identity=[Security.Principal.WindowsIdentity]::GetCurrent().User
    $acl=New-Object Security.AccessControl.DirectorySecurity;$acl.SetOwner($identity);$acl.SetAccessRuleProtection($true,$false)
    $acl.AddAccessRule((New-Object Security.AccessControl.FileSystemAccessRule($identity,'FullControl','ContainerInherit,ObjectInherit','None','Allow')))
    Set-Acl -LiteralPath $backupDirectory -AclObject $acl
    [IO.File]::WriteAllText((Join-Path $backupDirectory ('compose-env-before-'+(Get-Date -Format yyyyMMddHHmmss)+'.env')),$contents,[Text.UTF8Encoding]::new($false))
    $env:MYSQL_PWD=Read-Setting 'DB_PASSWORD'
    if(-not $env:MYSQL_PWD){throw 'Local MySQL root password is missing.'}
    $client=Join-Path $MySqlBin 'mysql.exe'
    $count=& $client --host=127.0.0.1 --port=3306 --user=root --batch --skip-column-names --execute="SELECT COUNT(*) FROM information_schema.tables WHERE table_schema='ecommerce_compose'"
    if($LASTEXITCODE -ne 0){throw 'Cannot inspect local Compose database.'}
    if([int]$count -eq 0){
        & $client --host=127.0.0.1 --port=3306 --user=root --execute="CREATE DATABASE IF NOT EXISTS ecommerce_compose CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci"
        if($LASTEXITCODE -ne 0){throw 'Cannot create the isolated Compose database.'}
        & (Join-Path $MySqlBin 'mysqldump.exe') --host=127.0.0.1 --port=3306 --user=root --single-transaction --skip-triggers --set-gtid-purged=OFF --column-statistics=0 --no-tablespaces --default-character-set=utf8mb4 "--result-file=$dumpPath" ecommerce
        if($LASTEXITCODE -ne 0){throw 'Reference database snapshot failed.'}
        $info=New-Object Diagnostics.ProcessStartInfo
        $info.FileName=$client;$info.Arguments='--host=127.0.0.1 --port=3306 --user=root --default-character-set=utf8mb4 ecommerce_compose'
        $info.UseShellExecute=$false;$info.CreateNoWindow=$true;$info.RedirectStandardInput=$true;$info.RedirectStandardOutput=$true;$info.RedirectStandardError=$true
        $process=New-Object Diagnostics.Process;$process.StartInfo=$info;[void]$process.Start()
        $stdout=$process.StandardOutput.ReadToEndAsync();$stderr=$process.StandardError.ReadToEndAsync()
        $inputFile=[IO.File]::OpenRead($dumpPath)
        try{$inputFile.CopyTo($process.StandardInput.BaseStream)}finally{$inputFile.Dispose();$process.StandardInput.BaseStream.Close()}
        $process.WaitForExit();if($process.ExitCode -ne 0){throw 'Compose snapshot import failed.'}
        $tables=& $client --host=127.0.0.1 --port=3306 --user=root --batch --skip-column-names --execute="SELECT table_name FROM information_schema.tables WHERE table_schema='ecommerce' AND table_type='BASE TABLE' ORDER BY table_name"
        if($LASTEXITCODE -ne 0){throw 'Reference table enumeration failed.'}
        foreach($table in $tables){if($table -notmatch '^[A-Za-z0-9_]+$'){throw 'Unexpected source table name.'}}
        $sourceSql='CHECKSUM TABLE '+(($tables|ForEach-Object{'ecommerce.'+$_})-join ',')+' EXTENDED'
        $targetSql='CHECKSUM TABLE '+(($tables|ForEach-Object{'ecommerce_compose.'+$_})-join ',')+' EXTENDED'
        $sourceChecks=@(& $client --host=127.0.0.1 --port=3306 --user=root --batch --skip-column-names "--execute=$sourceSql")
        if($LASTEXITCODE -ne 0){throw 'Reference checksums failed.'}
        $targetChecks=@(& $client --host=127.0.0.1 --port=3306 --user=root --batch --skip-column-names "--execute=$targetSql")
        if($LASTEXITCODE -ne 0){throw 'Compose checksums failed.'}
        $normalizedTarget=@($targetChecks|ForEach-Object{$_ -replace '^ecommerce_compose\.','ecommerce.'})
        if(Compare-Object $sourceChecks $normalizedTarget){throw 'Reference snapshot changed during copy; checksums differ.'}
        $references=& $client --host=127.0.0.1 --port=3306 --user=root --batch --skip-column-names --execute="SELECT COUNT(*) FROM information_schema.key_column_usage WHERE table_schema='ecommerce_compose' AND referenced_table_schema IS NOT NULL AND referenced_table_schema<>'ecommerce_compose'"
        if($LASTEXITCODE -ne 0 -or [int]$references -ne 0){throw 'Cross-database foreign key detected; Compose configuration was not switched.'}
        & $client --host=127.0.0.1 --port=3306 --user=root ecommerce_compose --execute="CREATE TABLE microservice_bootstrap (id INT PRIMARY KEY,project_name VARCHAR(100)); INSERT INTO microservice_bootstrap VALUES (1,'ecommerce-backend')"
        if($LASTEXITCODE -ne 0){throw 'Compose initialization marker failed.'}
    }else{
        $marker=& $client --host=127.0.0.1 --port=3306 --user=root --batch --skip-column-names ecommerce_compose --execute="SELECT project_name FROM microservice_bootstrap WHERE id=1"
        if($LASTEXITCODE -ne 0 -or $marker -ne 'ecommerce-backend'){throw 'Existing database is not a verified project Compose database; refusing to modify it.'}
    }
    $env:DIAGNOSTIC_DB_PASSWORD=$env:MYSQL_PWD
    $env:DIAGNOSTIC_JDBC_URL='jdbc:mysql://127.0.0.1:3306/ecommerce_compose?sslMode=DISABLED&allowPublicKeyRetrieval=true'
    $driver=Join-Path $env:USERPROFILE '.m2/repository/com/mysql/mysql-connector-j/9.7.0/mysql-connector-j-9.7.0.jar'
    $layout=@(java --class-path $driver scripts/ServiceDatabaseAdmin.java status)|Where-Object {$_ -like 'LAYOUT *'}|Select-Object -Last 1
    if($LASTEXITCODE -ne 0){throw 'Compose database layout inspection failed'}
    if($layout -eq 'LAYOUT UNACTIVATED'){
        $env:SERVICE_DATABASE_LAYOUT='legacy'
        try{java --class-path $driver scripts/Apply-LoadSchema.java;if($LASTEXITCODE -ne 0){throw 'Compose source schema migration failed.'}}
        finally{Remove-Item Env:SERVICE_DATABASE_LAYOUT -ErrorAction SilentlyContinue}
        $migrationBackup=Join-Path $backupDirectory ('ecommerce-compose-presplit-'+(Get-Date -Format yyyyMMddHHmmss)+'.sql')
        & (Join-Path $MySqlBin 'mysqldump.exe') --host=127.0.0.1 --port=3306 --user=root --single-transaction --routines --skip-triggers --skip-events --set-gtid-purged=OFF --column-statistics=0 --no-tablespaces --default-character-set=utf8mb4 "--result-file=$migrationBackup" ecommerce_compose
        if($LASTEXITCODE -ne 0){throw 'Compose migration backup failed'}
    }elseif($layout -ne 'LAYOUT ACTIVE'){throw 'Partial active Compose layout requires recovery'}
    $planPath=Join-Path $backupDirectory 'compose-service-credentials.json'
    $pending=$null
    if(Test-Path -LiteralPath $planPath){
        $pending=Get-Content -LiteralPath $planPath -Raw|ConvertFrom-Json
        if($pending.project -ne 'ecommerce-backend' -or $pending.source -ne 'ecommerce_compose'){throw 'Unrecognized private Compose credential plan'}
    }
    $credentials=@{}
    foreach($name in @('product','inventory','user','order')){
        $setting=$name.ToUpperInvariant();$account="ecommerce_compose_${name}_svc"
        $password=Read-Setting ($setting+'_DB_PASSWORD')
        if((Read-Setting ($setting+'_DB_USER')) -ne $account -or -not $password){
            $password=if($pending -and $pending.credentials.$name.user -eq $account){$pending.credentials.$name.password}else{Random-Key}
        }
        if($password -notmatch '^[A-Za-z0-9+/=]{40,100}$'){throw 'Invalid generated Compose credential'}
        [Environment]::SetEnvironmentVariable("SERVICE_DB_$($name.ToUpperInvariant())_PASSWORD",$password,'Process')
        Write-Setting ($setting+'_DB_PASSWORD') $password
        Write-Setting ($setting+'_DB_USER') $account
        Write-Setting ($setting+'_DB_NAME') ("ecommerce_compose_$name")
        $credentials[$name]=@{user=$account;password=$password}
    }
    @{project='ecommerce-backend';source='ecommerce_compose';credentials=$credentials}|ConvertTo-Json -Depth 5|Set-Content -LiteralPath $planPath -Encoding UTF8
    $env:SERVICE_DATABASE_MAINTENANCE='1'
    java --class-path $driver scripts/ServiceDatabaseAdmin.java prepare
    if($LASTEXITCODE -ne 0){throw 'Compose isolated database preparation failed'}
    java --class-path $driver scripts/ServiceDatabaseAdmin.java provision
    if($LASTEXITCODE -ne 0){throw 'Compose service account configuration failed.'}
    java --class-path $driver scripts/Apply-LoadSchema.java
    if($LASTEXITCODE -ne 0){throw 'Compose isolated operation schema update failed'}
    java --class-path $driver scripts/ServiceDatabaseAdmin.java verify
    if($LASTEXITCODE -ne 0){throw 'Compose service database privileges failed verification.'}
    java --class-path $driver scripts/ServiceDatabaseAdmin.java activate
    if($LASTEXITCODE -ne 0){throw 'Compose isolated layout activation failed'}
    if(-not(Read-Setting 'INTERNAL_SERVICE_KEY')){Write-Setting 'INTERNAL_SERVICE_KEY' (Random-Key)}
    Write-Setting 'COMPOSE_DB_NAME' 'ecommerce_compose'
    [IO.File]::WriteAllText($dotenv,$contents,[Text.UTF8Encoding]::new($false))
    Write-Output 'Four isolated Compose databases and own-database credentials are ready. Reference ecommerce business data was not modified.'
}finally{
    Remove-Item Env:MYSQL_PWD,Env:DIAGNOSTIC_DB_PASSWORD,Env:SERVICE_DATABASE_MAINTENANCE,Env:SERVICE_DATABASE_LAYOUT -ErrorAction SilentlyContinue
    foreach($name in @('PRODUCT','INVENTORY','USER','ORDER')){[Environment]::SetEnvironmentVariable("SERVICE_DB_${name}_PASSWORD",$null,'Process')}
    if(Test-Path -LiteralPath $dumpPath){Remove-Item -LiteralPath $dumpPath}
    Pop-Location
}
