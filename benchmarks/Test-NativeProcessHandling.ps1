$ErrorActionPreference='Stop'
. "$PSScriptRoot/../scripts/Invoke-CheckedNative.ps1"
$output=@(Invoke-CheckedNative -Executable powershell.exe -Arguments @('-NoProfile','-Command','[Console]::Error.WriteLine(123); [Console]::WriteLine(456); exit 0'))
if($output -notcontains '123' -or $output -notcontains '456'){throw 'Native stdout/stderr was lost'}
if($ErrorActionPreference -ne 'Stop'){throw 'Caller error policy was changed'}
$failed=$false
try {Invoke-CheckedNative -Executable powershell.exe -Arguments @('-NoProfile','-Command','[Console]::Error.WriteLine(789); exit 7') -FailureMessage 'expected failure'|Out-Null}
catch {if($_.Exception.Message -notmatch 'expected failure \(exit 7\)'){throw};$failed=$true}
if(-not $failed){throw 'A genuine native exit failure was ignored'}
if($ErrorActionPreference -ne 'Stop'){throw 'Error policy was not restored after failure'}
$parentPath=[IO.Path]::Combine($PSHOME,'..',(Split-Path $PSHOME -Leaf),'powershell.exe')
Invoke-CheckedNative -Executable $parentPath -Arguments @('-NoProfile','-Command','exit 0')
Write-Output 'PASS native stderr preserved without rejecting exit 0'
Write-Output 'PASS nonzero native exit rejected'
Write-Output 'PASS caller error policy restored'
Write-Output 'PASS executable paths containing parent-directory segments'
