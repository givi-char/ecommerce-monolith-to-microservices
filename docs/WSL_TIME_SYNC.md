# Local WSL time synchronization

On November 30 the benchmark preflight found the Minikube/Docker clock
15–18 seconds ahead of Windows, with repeated changes exceeding two seconds.
Ubuntu 24.04 had `systemd-timesyncd` active, polling `ntp.ubuntu.com` every
32 seconds, while the shared WSL kernel had `hv_utils.timesync_implicit=1`.
This is a conflicting synchronization arrangement described in
[Canonical's WSL documentation](https://ubuntu.com/wsl/docs/stable/explanation/time-sync/).
The related [WSL issue](https://github.com/microsoft/WSL/issues/12583) reports
similar timer-frequency and wall-clock symptoms; it is supporting context,
not proof that every latency failure here has that cause.

The live fix stopped Ubuntu's additional NTP client, then verified the Docker
clock settled to within approximately 0.05–0.07 seconds of Windows. The unit
was subsequently disabled as Canonical recommends for Ubuntu 24.04 using
Hyper-V implicit synchronization:

```powershell
wsl.exe -d Ubuntu -u root --exec systemctl disable --now systemd-timesyncd.service
./scripts/Sync-PerformanceClock.ps1
```

This is a local WSL environment correction, not a Kubernetes deployment setting.
Ubuntu's other processes, Docker and the application deployments were not
restarted for this correction. The shared clock also affects Docker Desktop;
do not automatically apply this command to arbitrary distributions or hosts.
Hyper-V remains the time synchronization provider. Windows time services,
clock-source settings and `.wslconfig` were not changed.

The prior unit state was active/enabled. Its explicit rollback is
`wsl.exe -d Ubuntu -u root --exec systemctl enable --now systemd-timesyncd.service`;
that restores the previous arrangement and can reintroduce the conflict.

Evidence is retained in `benchmarks/results/wsl-clock-after-ntp-stop-20261130.json`
and `runtime-clock-fixed-20261130.json`. Older failed or interrupted benchmarks
remain historical observations. The correction does not retroactively make
them passing results or establish that the clock explains their HTTP latency.

Run benchmarks through `Run-ServiceSuite.ps1`; its default preflight requires
clock alignment and its final probe rejects changed/uncertain correlation.
The explicit read-only `-CalibrateClockOffset` diagnostic option remains
available for stable offsets, but is unnecessary on the corrected local host.
