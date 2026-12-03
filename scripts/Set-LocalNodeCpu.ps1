param([Parameter(Mandatory=$true)][ValidateRange(2,64)][int]$Cpus)
$ErrorActionPreference='Stop'
$capacity=docker info --format '{{.NCPU}}'
if($LASTEXITCODE -ne 0) { throw 'Docker Desktop is unavailable.' }
if($Cpus -gt [int]$capacity) { throw "Requested $Cpus CPUs exceed Docker's $capacity CPUs." }
# Resize only the existing project Minikube container; preserve its disks and RAM.
docker update --cpus $Cpus minikube
if($LASTEXITCODE -ne 0) { throw 'Could not resize the existing local Minikube CPU quota.' }
$quota=docker exec minikube cat /sys/fs/cgroup/cpu.max
if($LASTEXITCODE -ne 0) { throw 'Cannot verify the applied CPU quota.' }
Write-Output "Minikube CPU quota: $quota (requested $Cpus CPUs). Kubelet capacity can still report the Docker VM CPU count."
