param([ValidateRange(1024,65535)][int]$Port=13306,[switch]$Refresh)
$ErrorActionPreference='Stop'
$root=Split-Path $PSScriptRoot -Parent
$statePath=Join-Path $root "benchmarks/results/mysql-forward-state-$Port.json"
$targetBody=kubectl --context=minikube --request-timeout=10s get pod mysql-0 -o json
if($LASTEXITCODE -ne 0){throw 'Cannot identify the current project MySQL Pod'}
$target=($targetBody -join "`n")|ConvertFrom-Json
if($target.metadata.labels.app -ne 'mysql' -or
   -not @($target.metadata.ownerReferences|Where-Object {$_.kind -eq 'StatefulSet' -and $_.name -eq 'mysql'}).Count){
    throw 'Unexpected owner for the MySQL forwarding target'
}
$previousState=$null
if(Test-Path -LiteralPath $statePath){try{$previousState=Get-Content -LiteralPath $statePath -Raw|ConvertFrom-Json}catch{}}
function Test-MySqlGreeting {
    $connection=New-Object Net.Sockets.TcpClient
    try {
        if(-not $connection.ConnectAsync('127.0.0.1',$Port).Wait(1500)){return $false}
        $stream=$connection.GetStream();$stream.ReadTimeout=1500
        $bytes=New-Object byte[] 5;$offset=0
        while($offset -lt 5){$read=$stream.Read($bytes,$offset,5-$offset);if($read -eq 0){return $false};$offset+=$read}
        # An initial MySQL ERR packet (e.g. connection capacity) still proves
        # forwarding works; let the authenticated client report the SQL error.
        return $bytes[3] -eq 0 -and $bytes[4] -in @(10,255)
    } catch {return $false} finally {$connection.Dispose()}
}
$listeners=@(Get-NetTCPConnection -LocalPort $Port -State Listen -ErrorAction SilentlyContinue)
if($listeners.Count -gt 0) {
    $owners=@($listeners.OwningProcess|Select-Object -Unique)
    foreach($ownerId in $owners){
        $owner=Get-CimInstance Win32_Process -Filter "ProcessId=$ownerId"
        if($owner.Name -ne 'kubectl.exe' -or $owner.CommandLine -notmatch '--context=minikube' -or
           $owner.CommandLine -notmatch 'port-forward\s+service/mysql' -or
           $owner.CommandLine -notmatch [regex]::Escape("${Port}:3306")) {
            throw 'Database port is occupied by an unrecognized process; no process was stopped'
        }
    }
    # A still-listening kubectl stream can refer to the Pod replaced by a
    # StatefulSet rollout. A greeting alone does not establish Pod ownership.
    $sameTarget=$previousState.context -eq 'minikube' -and $previousState.port -eq $Port -and
        $previousState.podUid -eq $target.metadata.uid -and $owners.Count -eq 1 -and
        $previousState.processId -eq $owners[0]
    if(-not $Refresh -and $sameTarget -and (Test-MySqlGreeting)){return}
    foreach($ownerId in $owners){Stop-Process -Id $ownerId;Wait-Process -Id $ownerId -Timeout 5 -ErrorAction SilentlyContinue}
    Write-Output 'Recreating stale project MySQL forwarding'
}
$stamp=Get-Date -Format yyyyMMddHHmmss
$forward=Start-Process -FilePath (Get-Command kubectl).Source -ArgumentList @('--context=minikube','port-forward','service/mysql',"${Port}:3306",'--address','127.0.0.1') -WindowStyle Hidden -RedirectStandardOutput (Join-Path $root "benchmarks/results/mysql-forward-$stamp.log") -RedirectStandardError (Join-Path $root "benchmarks/results/mysql-forward-$stamp-error.log") -PassThru
for($attempt=0;$attempt -lt 40;$attempt++) {
    if($forward.HasExited){throw 'MySQL forwarding exited before a valid database greeting; inspect its error log'}
    if(Test-MySqlGreeting){
        [ordered]@{context='minikube';port=$Port;processId=$forward.Id;podUid=$target.metadata.uid;
            createdUtc=[DateTime]::UtcNow.ToString('o')}|ConvertTo-Json|Set-Content -LiteralPath $statePath -Encoding UTF8
        return
    }
    Start-Sleep -Milliseconds 500
}
throw 'MySQL administrative port-forward did not become ready.'
