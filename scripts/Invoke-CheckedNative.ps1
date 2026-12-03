function Invoke-CheckedNative {
    param([Parameter(Mandatory)][string]$Executable,
          [string[]]$Arguments=@(),[string]$FailureMessage='Native command failed')
    if($Executable -match '[/\\]'){$Executable=(Resolve-Path -LiteralPath $Executable -ErrorAction Stop).ProviderPath}
    $command=Get-Command $Executable -CommandType Application -ErrorAction Stop|Select-Object -First 1
    $previousPreference=$ErrorActionPreference
    try {
        # Windows PowerShell promotes redirected native stderr to ErrorRecords.
        # Maven/Mockito and Docker print ordinary progress/warnings there.
        $ErrorActionPreference='Continue'
        & $command.Source @Arguments 2>&1 | ForEach-Object {
            if($_ -is [System.Management.Automation.ErrorRecord] -and
               $_.FullyQualifiedErrorId -notin @('NativeCommandError','NativeCommandErrorMessage')){throw $_}
            $_.ToString()
        }
        $nativeExit=$LASTEXITCODE
    } finally {$ErrorActionPreference=$previousPreference}
    if($nativeExit -ne 0){throw "$FailureMessage (exit $nativeExit)"}
}
