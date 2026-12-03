# Comprehensive verification in progress

Latest work spans Nov 19–20, 2026. Do not report it complete yet.

## Preserved first full load result

Source: results/services-2026-11-19T11-36-56-831Z.json.
Twelve original workload stages ran (100/300 RPS reads, 10 RPS login/checkout).
42,630 HTTP requests, 23,756 failed, 17,970 generator drops. The final consistency
probe did not finish; fixture cleanup did finish. Preparatory stock fault checks
all passed. These results are failures, not a zero-error capacity claim.

Observed Linux memory PSI about 57% some / 20% full, about 1 GiB swap, host free RAM
about 620 MiB (later 450 MiB). Redis previous logs show SIGTERM during the load;
new application Pods restarted, and Kubernetes API calls also timed out. Edge and
benchmark HAProxy containers remained running without OOM/restarts. Host-side
connection refusal therefore still needs separation from application capacity.

## Compact-profile changes — runtime validated

- Local performance JVM options in five Kube deployments and Compose now use
  -Xms32m -Xmx128m -XX:+UseSerialGC -XX:TieredStopAtLevel=1 and 48m code cache.
  CPU/memory ceilings and HPA min2/max3 remain bounded. This is a measured
  experiment, not a promise: C1-only compilation can reduce steady throughput.
- Redis/MySQL liveness uses a TCP socket without spawning health-check processes;
  startup/readiness retain protocol checks. Readiness frequency is ten seconds.
  A protocol-level hang with an open socket is removed by readiness but is not
  itself detected by TCP liveness; this tradeoff is explicit.
- Finalize applies and waits for Redis/MySQL configuration before app rollout.
- Load reports capture the actual deployed image/resource/JVM settings before
  timing. Do not infer runtime configuration from mutable source manifests.
- CI now has a dedicated MySQL concurrency job in addition to the six-module
  matrix. Prepared locally; not pushed or executed remotely.
- README distinguishes the monolith reference from the migrated storefront and
  links docs/MICROSERVICE_OPERATION.md. Legacy author attribution retained.

JVM reference: https://docs.oracle.com/en/java/javase/21/gctuning/available-collectors.html
Probe reference: https://kubernetes.io/docs/concepts/workloads/pods/probes/

## Backup follow-up

Original restore guard discovered four stored procedures (data generators), with
no triggers/events. Backup-LocalDatabase now captures routines, restores into a
unique temporary database, compares table checksums and routine body hashes, and
never invokes those routines. Active triggers/events still require an explicit
safe restore policy. Credentials are not printed; dumps are private and ignored.
The corrected backup passed on Nov 20: 18 tables and four routine definitions
restored/compared successfully. Private dump and metadata are in database/backups;
public log: results/comprehensive-backup-verified.log. Earlier failed attempts
were interrupted or used a stopped Docker/stale API endpoint and remain failures.

## Current environment recovery

Nov 20: Docker Desktop was off. Started it hidden; existing minikube container
came up with a new published API port (60932 instead of 59219), kubelet/API stopped.
Updated only the minikube context and started the existing v1.34.0 cluster.
Compact-profile rollout completed, with the backup verified first. The full live
functional test passed 33/33 with cleanup (functional-2026-11-20T06-44-20-475Z.json).
An additional stale MySQL forwarding defect was fixed: a listening port now needs
a MySQL greeting; only a verified project-owned stale kubectl process is replaced.
Failed functional fixture cleanup is reconciled using guarded marked IDs.
Monitoring smoke now waits for all current ready Pods to be scraped and ignores
terminated discovery targets, instead of falsely failing immediately after rollout.
No WSL-wide shutdown, unrelated Windows process termination or cluster deletion.

## New verified load result

Source: results/services-2026-11-20T06-46-35-697Z.json. All twelve original stages
passed: 60,600 HTTP requests, zero failures, zero generator drops, all p95 below
one second. Stock/order consistency and fixture cleanup passed. This is a measured
deployment result, not a per-pod/unlimited-traffic guarantee. Host/Docker restarted
between the two experiments, so the difference cannot be attributed exclusively
to the JVM flags in a strictly controlled A/B comparison.

## Automatic VPA follow-up

User explicitly requested automatic vertical scaling with HPA. VPA 1.6.0 is now
installed, memory-only InPlaceOrRecreate policies on all five applications. HPA
remains CPU-only, min2/max3. In an isolated canary, automatic VPA changed requests
96 -> 192 MiB and limits 256 -> 512 MiB in 32.95 seconds, confirmed by the kernel
cgroup ceiling. Same Pod UID/restart count: in-place resize. CPU unchanged; canary
cleanup passed. Raw result: results/vpa-automatic-20261120110902.json. Full details:
k8s/vpa/README.md. The full HPA+VPA service load run also passed all twelve stages:
results/services-2026-11-20T07-11-17-584Z.json, 60,600 requests, zero failures/drops,
stock/order consistency and cleanup passed. Maximum stage p95 174.96 ms.
All-five-service third-Pod timing is now running separately at 600 RPS, with
VPA still enabled; the first product third-Pod request was observed at 14.78s
and readiness at 44.82s. Do not claim all five until the run finishes.

## Required continuation

1. Cluster recovery and backup validation completed; verify temporary restore
   cleanup metadata without exposing private dump contents.
2. Finish the HPA+VPA timing and final functional replay. Both complete service
   suites (before and after VPA), initial functional test and VPA resize passed.
3. Compare memory/latency/errors/drop counts, retaining the failed Nov 19 baseline.
4. Run failover, HPA third-Pod timing and safe browser QA sequentially, not during
   measured service-load stages. Verify backup cleanup and final health.
5. Document measured limits and remaining infrastructure/legacy parity gaps.

VPA is automatic (not Off/Initial). It cannot create host RAM or automatically
raise an already-running Java -Xmx flag. CPU resources remain owned by the existing
static CPU configuration and CPU-based HPA replica decisions.
