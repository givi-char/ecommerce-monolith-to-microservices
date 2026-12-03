# HPA and VPA coexistence verification — 2026-11-20

## Configuration

All five applications have automatic horizontal and vertical policies:

- HPA owns replica count, using CPU utilization: min 2, max 3, target 60% of
  the unchanged 250m CPU request. CPU limit stays two cores per application Pod.
- VPA owns only memory requests and limits, in InPlaceOrRecreate mode. It does
  not change the CPU denominator used by HPA. Memory request bounds are in
  k8s/vpa/application-vpas.yaml; limits retain the request/limit ratio.
- Memory resizePolicy is NotRequired. The supported kernel path was tested
  without replacing the Pod or restarting the container.
- Final PDBs preserve two ready replicas for voluntary eviction. With only two
  ready replicas, fallback eviction is blocked; supported in-place resize can
  continue. PDBs do not prevent an involuntary process/node failure.
- Installer preflight rejects an HPA using memory or an unexpected replica range.
  VPA webhook admission is limited to labelled application Pods in default.

CPU and memory are intentionally separate ownership domains. This avoids the
same-resource HPA/VPA feedback problem; it does not eliminate finite shared CPU,
RAM, database or network capacity.

## Actual automatic vertical change

[Final raw result](results/vpa-automatic-20261120115604.json):

| Observation | Before | After |
|---|---:|---:|
| Memory request | 96 MiB | 192 MiB |
| Memory limit | 256 MiB | 512 MiB |
| CPU request | 100m | 100m |
| CPU limit | 1 core | 1 core |

The isolated, deliberately under-requested gateway canary was resized by VPA in
27.86 seconds. Kernel memory.max was 536870912 bytes. Pod UID and restart count
were unchanged. No resize/recommendation was manually patched to fake success.
The canary and its VPA were deleted afterward.

A separate real server-side admission dry-run created no running workload. Its
96/256 MiB input was admitted as 192/512 MiB, with CPU unchanged. Since no Pod was
persisted, the updater could not change this result afterward: this proves the
webhook path used for newly created HPA replicas as well as the updater path.
All five real application Pods' CPU settings were also checked unchanged.

The earlier independent proof applied in 32.95 seconds:
[initial raw result](results/vpa-automatic-20261120110902.json).
These are automatic rightsizing checks, not a guarantee of RAM growth per user.
The JVM heap cap remains 128 MiB; container memory resize does not dynamically
raise -Xmx inside an existing JVM.

## Measured service load

[Complete HPA+VPA service run](results/services-2026-11-20T07-11-17-584Z.json):
60,600 HTTP requests, zero failures, zero generator drops, all twelve original
stages passed p95 < 1 second. Five reads were tested separately at 100/300 RPS
for thirty seconds each; login and checkout at 10 RPS. Worst stage p95 174.96 ms.
Stock/order consistency and fixture cleanup passed. This was before tightening
PDB minAvailable from one to two; the stricter final configuration is being
revalidated in results/hpa-vpa-final-service-suite.log.

Final functional replay:
[functional-2026-11-20T07-57-58-831Z.json](results/functional-2026-11-20T07-57-58-831Z.json),
33/33 assertions passed and fixture cleanup completed.

## Horizontal changes while VPA was enabled

[Raw timing result](results/autoscaling-2026-11-20T07-19-31-369Z.json) and
[full timing report](AUTOSCALING_TIMINGS.md). Each service began at two ready
replicas. Real 600 RPS read workloads ran for 120 seconds; no manual scale/CPU
stress injection was used. All five reached three ready Pods and all returned
to two ready replicas after the load.

| Application | Third requested after s | Third ready after s | HTTP failures | Generator drops |
|---|---:|---:|---:|---:|
| product-service | 14.78 | 44.82 | 119 | 14 |
| inventory-service | 19.54 | 44.60 | 0 | 0 |
| user-service | 16.33 | 41.37 | 0 | 0 |
| order-service | 7.26 | 62.00 | 0 | 5899 |
| api-gateway | 19.59 | 39.67 | 3 | 0 |

These rows prove scaling, not a full performance pass at 600 RPS. Product failures
were connection refusals; gateway failures were three connection resets. The
recorded gateway Pods were not restarted/replaced when the third became ready.
Order's generator reached its 1000-inflight ceiling (samples show scheduling lag
only a few milliseconds at the first drop); p95 was 2246.58 ms. Removing that
ceiling would not establish capacity and could convert drops into timeouts.
The exact bottleneck for higher load is not declared solved or attributed solely
to VPA. Both results and failure/drop samples remain visible.

Timings are approximate five-second observer samples from load start. They are
not exact internal controller timestamps. A requested Pod is not ready capacity.
This single-node result does not establish all-fifteen-Pod simultaneous capacity,
node/MySQL HA, unlimited traffic, or superiority to a resource-matched monolith.

## Operations

```powershell
# Install/reconcile and prove automatic memory resizing plus CPU ownership.
powershell -NoProfile -File scripts/Finalize-Performance.ps1 -VerticalAutoscalingOnly
# Reverify an existing installation and its two-ready-Pod availability policy.
powershell -NoProfile -File scripts/Finalize-Performance.ps1 -VerticalVerificationOnly
```

See [component/policy details](../k8s/vpa/README.md) and
[microservice operation](../docs/MICROSERVICE_OPERATION.md). VPA is pinned to 1.6.0
for this Kubernetes 1.34 environment. Credentials/keys are private and not printed;
backup dumps and webhook keys are excluded from Git and the root Docker context.
