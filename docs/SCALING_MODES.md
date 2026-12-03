# Select an autoscaling mode

All three modes were [verified locally](../benchmarks/SCALING_MODES_VERIFICATION.md).

Run from the repository root. These commands operate on the five applications
in `minikube/default`; database and Redis scaling are unchanged.

```powershell
# CPU-driven replica count 2..3, fixed per-Pod RAM.
powershell -NoProfile -File scripts/Set-ScalingMode.ps1 -Mode Hpa
# Two replicas per application, automatic memory sizing.
powershell -NoProfile -File scripts/Set-ScalingMode.ps1 -Mode Vpa
# CPU-driven replica count 2..3 plus automatic memory sizing.
powershell -NoProfile -File scripts/Set-ScalingMode.ps1 -Mode Both

# Read selection, verify actual state, or preview a change.
powershell -NoProfile -File scripts/Get-ScalingMode.ps1
powershell -NoProfile -File scripts/Verify-ScalingMode.ps1
powershell -NoProfile -File scripts/Set-ScalingMode.ps1 -Mode Hpa -WhatIf
# Exercise all three modes and restore Both even after a verification failure.
powershell -NoProfile -File scripts/Verify-ScalingModes.ps1
# Retry memory-enabled modes after correcting a failed memory observation.
powershell -NoProfile -File scripts/Verify-ScalingModes.ps1 -StartAt Vpa
```

VPA controls memory only in both VPA-enabled modes. CPU requests remain 250m;
JVM heap remains bounded independently of VPA. HPA targets 15% CPU for the
catalog path (`product-service` and `api-gateway`) and 70% for the other three
services. It keeps Product and API Gateway at three ready Pods to absorb sudden
catalog bursts; the other services scale between two and three. Product and
Gateway therefore trade one extra warm Pod each for shorter burst response time.
VPA adjusts memory requests and limits within the service-specific bounds.

HPA-only mode removes all five VPA policies and their memory recommendations;
only the five CPU HPAs remain active. The deployment templates retain static
memory requests/limits as Kubernetes resource budgets: 320Mi request/512Mi
limit for backends, 256Mi/512Mi for the gateway. Selecting VPA or Both recreates
the VPA policies from the checked-in manifest. Switching may take several
minutes; complete it before a timed benchmark. The declared rolling strategy
preserves two ready replicas during replacement.

VPA-only removes the five named HPAs and fixes each Deployment at two replicas.
Shared VPA controllers and the webhook stay installed in every mode. The switch
requires the existing managed VPA installation and refuses competing autoscalers.

Selection is persisted in ConfigMap `ecommerce-scaling-mode` with Applying,
Ready or Failed state. Partial changes are rejected as a working mode; rerun
the intended Set command to recover. A local mutex rejects simultaneous switches.
Do not run independent deployment tools during a transition.
`Finalize-Performance.ps1` deployments and `Apply-AutoscalingPolicy.ps1` retain
selection. Explicit VPA installation is a bootstrap operation enabling both;
use Set afterward to choose another mode. Direct manifest application can
override selection; verification detects drift.

The three-mode test checks every application's policies, live resources and
HTTP smoke. Bounded, unexposed canaries prove CPU-driven scale-up/down and
automatic memory resizing. Real webhook dry-runs check enabled/disabled memory
admission. No business data is written by the canaries. Results are saved under
`benchmarks/results`. These checks establish controller behavior, not peak-load
capacity or guaranteed zero errors. With two ready replicas, PDB protection can
block VPA eviction fallback; in-place resizing remains available.

The memory verifier reads the actual kernel page size and requires the kernel
ceiling to equal the declared byte limit rounded down to whole pages. VPA's
proportional sizing can produce non-page-aligned limits; exact unrounded byte
equality would falsely reject an applied resize.
