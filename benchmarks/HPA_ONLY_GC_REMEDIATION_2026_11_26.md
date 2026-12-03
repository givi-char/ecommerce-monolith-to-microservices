# HPA-only runtime remediation

**Memory headroom update complete; performance acceptance remains failed.**
MySQL's live kernel ceiling is now 1GiB. Final verification retained Hpa mode,
five VPAs Off, all applications with two ready replicas and bounds 2..3.
The latest full run completed but passed only 7/12 stages; do not cite an older
passing short run as the current outcome.

Operational selection: Hpa, all five memory VPAs Off. Each application has
two minimum replicas and a maximum of three. Memory remains fixed: 512MiB
limit per Pod, 320MiB backend requests and 256MiB gateway request. All JVMs
use heap 32..128MiB, G1 with a 100ms pause target, C1 compilation, two visible
processors and a 128MiB maximum code cache. The pause target is not a guarantee.

Runtime images use a CDS archive; the deployed process maps were verified.
Product, inventory, user and gateway use `cds-v1`; order uses `cds-v2`, adding
a bounded read-only user-history readiness warmup. Archive training has no
network access or real database/JWT credentials. No business-data migration is
part of these runtime changes. See [JVM configuration](../docs/JVM_RUNTIME.md).

## Evidence and diagnosis

The original 48MiB code cache had only approximately 18..23MiB used, but JVM
code-cache allocation heuristics caused SerialGC major pauses of up to 3.699s.
This was not code-cache exhaustion. Raising the maximum to 128MiB passed one
short suite, but a 120-second order trial still recorded major pauses of
5.368s/4.329s, 15 failed requests and 1,809 generator drops. That failed result
is retained in `results/services-2026-11-25T12-59-36-341Z.json`.

An isolated order G1 repeat completed 36,000 requests without errors/drops,
p95 889.63ms (`services-2026-11-25T13-26-57-190Z.json`). This did not establish
that the complete five-service profile was fixed. The subsequent all-G1 run
`services-2026-11-25T13-58-49-061Z.json` had multi-hour timing interruptions;
its incomplete capacity result is invalid. Earlier order latency failures in
that run remain observations. A timing-continuity guard now aborts interrupted
runs explicitly, with five passing focused tests. Normal scheduling delays,
HTTP deadlines and generator drops remain measured. Test processes temporarily
prevent automatic Windows idle sleep and release the request afterward.

A fresh G1 run without CDS (`services-2026-11-26T06-31-57-546Z.json`) still had
26 product failures/415 drops and 627 gateway failures/5,050 drops. The cause
of every transport failure was not established; do not label them proven OOMs.
A later product-only diagnostic completed 36,000 requests with zero failures
or drops, p95 33.24ms (`services-2026-11-26T07-49-53-821Z.json`). Its 39 runtime
snapshots showed the proxy running, no proxy OOM kills and no product restarts,
while host free RAM reached 175MiB. Host/VM memory pressure is a remaining
environment constraint; raising Pod limits cannot add physical RAM.

CDS reduced sampled application memory, but measurements are snapshots under
different runtime conditions, not a controlled memory-capacity comparison.
A CDS-v1 full run (`services-2026-11-26T10-59-30-638Z.json`) completed 60,600
requests with zero HTTP failures/drops, consistency and cleanup, yet passed
only 11/12 latency stages: initial order 100-RPS p95 was 2309.04ms. That failure
is preserved. G1 maximum pauses were below one second in the queried window;
SQL acquisition also stalled, so GC alone did not explain the whole delay.

Order readiness previously exercised an empty user-history query and a global
order page. It now also reads a nonempty user-history page, when existing data
allows it, before becoming ready. It performs no database writes, periodic
warmups or remote authentication calls. Its two focused tests and the remaining
order tests passed (22 total reports, zero failures/errors/skips). The deployed
CDS-v2 functional check passed 33 assertions with fixture cleanup. Its targeted
order repeat (`services-2026-11-26T12-44-33-562Z.json`) processed 12,000 requests
without failures/drops: p95 31.72ms at 100 RPS and 194.32ms at 300 RPS.

## Validation scope

The complete CDS-v2 repeat `services-2026-11-26T13-01-41-195Z.json` completed
60,600 requests, zero HTTP failures/drops, consistency and fixture cleanup.
It passed 11/12 stages; product 300-RPS p95 was 1790.48ms. Order passed at
58.67/554.97ms for 100/300 RPS. This remains a failed full latency acceptance
run. Product history in `latency-evidence-2026-11-26T13-08-39-364Z.json` shows
GC maxima 149/49/114ms, heap peaks 80..88MiB and working sets below 376MiB;
these observations do not establish application heap exhaustion. SQL connection
acquisition reached 1.191s and connection usage 3.532s. The precise initiating
cause of that SQL delay remains unresolved.

MySQL itself was measured at 795,779,072 bytes against a 805,306,368-byte cap
(approximately 759/768MiB), with zero sampled OOM events. Its fixed limit was
raised to 1GiB and request to 768MiB, retaining a 256MiB InnoDB buffer pool.
This creates database headroom, without claiming to explain or fix every
earlier latency stall. Application Pod limits and VPA Off selection are unchanged.

The post-resize sustained order run
(`results/services-2026-11-26T13-20-42-587Z.json`) sent 34,558/36,000 planned requests, zero
HTTP failures but **1,442 generator drops**, p95 **3647.75ms**: it failed strict
acceptance. Its history (`latency-evidence-2026-11-26T13-23-54-572Z.json`) showed
MySQL working set peaking near 521MiB and order Pods below 323MiB, with order
GC maxima 171/234/162ms. SQL acquisition reached 3.256s and internal account
introspection 3.163s. More heap is not established as the remedy. The MySQL
headroom fix is complete; sustained latency/queueing remediation remains open.
Investigate the SQL/introspection path and host scheduling under simultaneous
load before increasing database pools, request deadlines or application RAM.

Final full-profile run: `results/services-2026-11-26T13-23-32-322Z.json`.
It completed all twelve stages: 59,514 requests, zero HTTP failures, **1,086
generator drops**, stock/order consistency and fixture cleanup passed. Seven
stages passed. Failures were product 100 RPS (p95 1455.92ms), order 300 RPS
(3562.85ms, 117 drops), gateway 100 RPS (4115.28ms), gateway 300 RPS
(5829.45ms, 969 drops), and checkout 10 RPS (4213.54ms). The machine's capacity
was not established as adequate for the offered workload. Memory headroom
alone did not resolve the stalls. See [full stage table](SERVICE_RESULTS.md).

Final state is saved in `results/mysql-memory-final-state.json` (13:37:16 UTC):
all application Pods ready with zero restarts, MySQL ready with zero restarts
since its intentional rollout, five VPAs Off, five HPAs 2..3/current 2,
actual MySQL limit 1,073,741,824 bytes, host free RAM 598MiB. Redis was ready
with one historical restart. `results/redis-final-restart-state.json` identifies
its termination as `Error`, exit 255, on 2026-11-20 at 12:54:26 UTC, before
these tests; current Redis memory event counters were zero. It is not evidence
of an OOM or a restart during this validation. Test proxy and temporary Services were removed; the
temporary Windows sleep-prevention request was released.

Acceptance remains zero HTTP failures and generator drops,
p95 below 1,000ms in every stage, final consistency and fixture cleanup. No
threshold, HTTP deadline or unsafe-POST retry was relaxed to obtain a pass.

Read workloads are sequential through each Kubernetes Service and available
replicas. Login and checkout are separate 10-RPS stages. A 300-RPS result is
not a count of simultaneous users, nor proof that every service sustains that
rate simultaneously. Single-node host/database failure, broader datasets,
soak tests and a resource-matched monolith comparison remain separate work.
No unlimited-load or unconditional zero-failure claim is established.
