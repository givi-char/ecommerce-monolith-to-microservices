# Automatic memory VPA with CPU HPA

Select HPA-only, VPA-only or combined operation using
[the mode switch](../../docs/SCALING_MODES.md). The description below refers to
VPA-enabled modes; HPA-only removes the VPA objects and their memory policies.

Five application VPAs use `InPlaceOrRecreate`, not recommendation-only `Off` or
creation-only `Initial`. CPU HPA remains the only controller of replica counts
and CPU utilization; each VPA controls **memory requests and limits only**.

| Application | HPA replicas | HPA metric | VPA minimum memory request | VPA maximum memory request |
|---|---:|---|---:|---:|
| product-service | 3..3 | CPU | 256 MiB | 384 MiB |
| inventory-service | 2..3 | CPU | 224 MiB | 352 MiB |
| user-service | 2..3 | CPU | 224 MiB | 320 MiB |
| order-service | 2..3 | CPU | 256 MiB | 352 MiB |
| api-gateway | 3..3 | CPU | 160 MiB | 256 MiB |

These bounds apply to requests. `RequestsAndLimits` adjusts the memory limit
proportionally to the existing request/limit ratio; the maximum request is not
the maximum limit. The live Pod, rather than its Deployment fallback template,
contains the effective resources. CPU requests stay at 250m. The updated application
templates omit individual CPU quotas after measured throttling under load; the
local node retains its aggregate ten-core quota. The rollout and load evidence
for that follow-up is recorded in
[failure remediation](../../benchmarks/FAILURE_REMEDIATION_2026_11_20.md).
The Java heap cap remains 128 MiB; in-place container resizing does not
automatically enlarge an already-running JVM heap.

## Installation and verification

```powershell
powershell -NoProfile -File scripts/Finalize-Performance.ps1 -VerticalAutoscalingOnly
# Recheck an existing installation without reinstalling controllers.
powershell -NoProfile -File scripts/Finalize-Performance.ps1 -VerticalVerificationOnly
```

This installs VPA 1.6.0 for the existing Kubernetes 1.34 Minikube cluster. The
installer checks CPU-only HPA ownership before enabling memory VPA, refuses an
unmanaged VPA installation, vendors the pinned upstream CRD/RBAC and uses
project-prefixed RBAC role names. Controllers have bounded CPU/RAM budgets and
only watch VPA objects in the application namespace. The webhook only admits
labelled application Pods in `default`; `failurePolicy: Ignore` avoids blocking
HPA replica creation if admission is unavailable.

Webhook keys are generated privately under ignored `database/backups/vpa-tls`,
stored in the Kubernetes Secret and never printed. The installer checks server
certificate expiry. The certificate is valid for one year; renewal must be
performed before expiry rather than silently ignoring a broken webhook.

The verifier creates an isolated, unexposed gateway canary with an intentionally
small initial memory request. It then creates its VPA and observes recommendations,
Pod resources, identity/restart count and the kernel cgroup memory ceiling.
It never manually resizes the Pod or patches a recommendation to simulate success.
The canary Deployment and VPA are deleted afterward.

Verified on Nov 20, 2026:

- Memory request **96 -> 192 MiB**, memory limit **256 -> 512 MiB**.
- Actual kernel limit **536870912 bytes**.
- Applied automatically after approximately **32.95 seconds** from policy activation.
- Same Pod UID and no additional container restart: **in-place resize**.
- Canary CPU unchanged; at this initial verification all application Pods retained
  250m requested / 2 CPU limited. The later CPU burst policy preserves requests
  and omits application CPU limits; its verifier checks the kernel's `max` quota.
- Five CPU HPAs remained min2/max3; canary cleanup completed.

Raw proof: [vpa-automatic-20261120110902.json](../../benchmarks/results/vpa-automatic-20261120110902.json).
The final repeat with the two-ready-Pod disruption budgets applied in 27.86s:
[vpa-automatic-20261120115604.json](../../benchmarks/results/vpa-automatic-20261120115604.json).
It also verified real webhook admission using a server-side dry-run of a new Pod:
the 96/256 MiB template was admitted as 192/512 MiB, without changing CPU.
This dry-run cannot be modified afterward by the updater, so it separately
validates the new-Pod path used when HPA creates a replica.
This proves automatic correction of under-requesting, not memory consumption
growing as a function of an arbitrary number of users.

## Behavior and boundaries

The recommender samples every thirty seconds and aggregates a thirty-minute
memory window with a fifteen-minute decay half-life for this local experiment.
VPA is gradual rightsizing, not per-request burst admission. HPA is still needed
for CPU-driven scale-out. Bounds prevent unbounded resource recommendations;
neither controller creates physical host RAM.

Memory resize is attempted in place when supported. If it cannot be applied in
place, VPA can recreate a Pod through its updater; existing PDBs keep at least
two replicas available during voluntary eviction; with only two ready Pods,
fallback eviction is blocked while in-place resize remains available. This does not guarantee that
every in-flight request succeeds or provide node/MySQL high availability.

Existing Deployment manifests remain valid static fallbacks if VPA is removed.
Do not add memory to the HPA metrics or CPU to VPA controlledResources without
redesigning the ownership model and rerunning the tests.

Sources: [pinned installation/compatibility](https://github.com/kubernetes/autoscaler/blob/vertical-pod-autoscaler-1.6.0/vertical-pod-autoscaler/docs/installation.md),
[VPA/HPA limitations](https://github.com/kubernetes/autoscaler/blob/vertical-pod-autoscaler-1.6.0/vertical-pod-autoscaler/docs/known-limitations.md),
[upstream VPA](https://github.com/kubernetes/autoscaler/tree/vertical-pod-autoscaler-1.6.0/vertical-pod-autoscaler).
Upstream vendored files retain their original licensing/attribution.
