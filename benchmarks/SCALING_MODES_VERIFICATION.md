# Three autoscaling modes verified

Current operational selection (2026-11-26): Hpa, with all five VPAs Off.
The combined-mode final state described below belongs to the earlier mode-switch
verification, not the current HPA-only remediation run.

Verified on 2026-11-25 against the existing Minikube cluster. All five
applications passed policy/live-resource and HTTP smoke checks in each mode.

| Mode | Application state verified | Isolated controller proof |
|---|---|---|
| Hpa | Five CPU HPAs, bounds 2..3, memory VPA Off; live fixed RAM restored | CPU load caused 1->2 ready replicas in 48.42s; removing load caused 2->1 in 21.67s; disabled memory admission left resources unchanged |
| Vpa | No application HPAs; every Deployment had two ready replicas; memory-only VPA active | Corrected repeat grew request 96->192Mi and limit 256->512Mi in 54.71s, same Pod UID/restart count, kernel limit 536870912 bytes |
| Both | Five CPU HPAs and five memory VPAs active; CPU requests remained 250m | CPU scale-up/down in 43.19s/32.08s; memory resize applied in place in 49.14s; admission and actual kernel limits checked |

The CPU canaries deliberately use bounds 1..2 and at most 100m CPU per Pod;
these timings do not measure a business service's third-Pod startup. Memory
canaries are isolated gateway copies. Neither canary type is selected by an
application Service or writes business data. All canary cleanup checks passed.
This verifies controller operation and ownership, not peak-load capacity.

Evidence under `results/`:

- `scaling-modes-20261125145225.json`: all three modes passed; restored=true.
- `hpa-automatic-20261125145245.json`: HPA-only automatic scale-up/down.
- `vpa-automatic-20261125150200.json`: corrected VPA-only repeat, 54.71s.
- `hpa-automatic-20261125150517.json`: combined-mode CPU scale-up/down.
- `vpa-automatic-20261125150637.json`: combined-mode memory/kernel/admission proof.
- `functional-2026-11-25T11-05-52-740Z.json`: post-transition functional checks
  passed 33/33, including registration, login, authorization, idempotent checkout
  and stock consistency; cleanupCompleted=true.
- `scaling-modes-verification.log`, `scaling-mode-vpa-corrected.log` and
  `scaling-modes-final-smoke.log`: execution and final HTTP verification.

## Observer correction

The first VPA-only observation used exact declared-byte equality. VPA initially
requested a proportional limit of 357913941 bytes, while the actual kernel
ceiling was 357912576 bytes: exactly rounded down to 4096-byte pages. Kubernetes
reported ResizeCompleted and the running Pod had already resized. The old
observer only accepted a later page-aligned recommendation at 473.8s; that value
is retained in `vpa-automatic-20261125145649.json` and is not the first-resize
latency. The verifier now queries the kernel page size and requires exact
page-aligned equality plus an actual limit increase. The corrected repeat and
combined-mode proof passed. No manual Pod resize or recommendation patch was
used to make either repeat pass.

An earlier overlapping test attempt was rejected by the local transition mutex
(`scaling-modes-20261125145024.json`); its failure is retained. It did not apply
another mode over the transition already running.

The final selected state is **Both**: five application HPAs, five active memory
VPAs, two ready replicas per application at idle. Reapplying Both produced no
Deployment template changes. All three `-WhatIf` commands passed server-side
policy validation; PowerShell source parsing passed. Application source and
images were unchanged by this mode-switch work.

Use [the switch commands](../docs/SCALING_MODES.md) before a timed benchmark.
Previous failed load results in [current status](CURRENT_STATUS.md) remain
unresolved performance evidence; successful controller checks do not erase them.
