# Catalog overload remediation

## Confirmed failure

The original broad-catalog run is retained as
`results/capacity-microservices-2026-11-30T10-35-28-680Z.json`; its original table
is [the baseline report](CAPACITY_BASELINE_2026_11_30.md). Five profiles completed
but failed acceptance. The large-page phase sent 6,000 requests, with 5,060
failures. Merely adding replicas did not remove its shared SQL bottleneck.

Product logs in `results/product-capacity-errors-20261130.log` confirm
`SQLTransientConnectionException` and `CannotCreateTransactionException` when
all 16 connections were busy and acquisition exceeded the existing 2000ms
deadline. The corresponding first 500 responses took approximately two seconds;
proxy queuing/recovery and the unchanged ten-second client deadline produced
the later 503s/timeouts. This is not an inference based only on RAM charts.

## Query and implementation

The previous repository query joined categories and brands before LIMIT/OFFSET.
For an offset of 14,000 and size 100, MySQL's actual plan performed both related
table lookups **14,100 times**. The new read model first selects at most 100 IDs
in a limited derived table, joins products/categories/brands only for those IDs,
and maps the existing response DTO directly. Its actual plan performs the outer
lookups **100 times**. The SQL and observed plans are
`catalog-read-plan.sql` and `results/catalog-read-plan-20261130.txt`.

Single-query timings are contextual observations, not a controlled before/after
capacity result: buffer/JIT/host state can differ. The row-loop reduction is
visible in the actual plans; acceptance still depends on the unchanged load plan.

The new `CatalogPageReader` applies to bounded unsorted/id-sorted pages up to
100 records, in either direction. Other sorts/search retain the existing
repository path. Page values are bound parameters and sort direction comes only
from fixed ASC/DESC constants. All DTO fields, exact money, related names,
ordering and total counts are retained. The existing service read-only
transaction also binds JDBC so the page/count retain the same transaction scope.
No broader cache was introduced; fresh checkout price reads and writes remain
on their existing paths.

For the SQL-only candidate, no application/SQL memory limits, CPU ceilings, SQL pool sizes, thread counts,
HPA bounds, VPA selection, queue/deadline limits or workload criteria were changed
for this candidate. The profile JSON/seed/sequence remains the original plan.

## Validation before load

Product verification passed **19 tests, zero failures/errors/skips**, adding four
database-backed tests for deep-page field equality and zero entity hydration,
fresh uncached values/totals, final/empty page counts, and fallback sort behavior.
The unchanged other module reports plus these tests total 85; see
`results/catalog-reader-junit-verification-20261130.json`.

The separately tagged `ecommerce-product-service:catalog-pages-v1` image was built
from the verified JAR using the same offline CDS runtime Dockerfile. Its JAR hash
is recorded in `results/catalog-page-reader-image-verification-20261130.json`.
Rolling deployment and live performance smoke passed; all 33 functional checks
passed with cleanup in `results/functional-2026-11-30T11-31-53-272Z.json`.
Kubernetes and Compose reference the same candidate tag. Other images remain
unchanged.

The rerun begins from two ready Pods per application without manual scale-down;
the baseline observations are `results/catalog-reader-baseline-20261130.json`.
The five original profiles and, if they pass, the independent full service suite
are assessed separately in `results/catalog-reader-validation-index-20261130.json`.
Do not treat image/unit/functional success as a passing capacity result.

## SQL-only candidate outcome and database CPU allocation

The SQL-only candidate improved the 300-RPS ramp stage to 9,000 requests with
zero HTTP failures/drops and p95 87.8ms. Its first 600-RPS spike still dropped
6,628 arrivals, despite zero HTTP failures, with p95 2755.67ms; the warmed
600-RPS ramp also dropped 2,745 arrivals with p95 2568.5ms. Those remain failed
capacity results. The run was stopped before further resource changes;
`results/catalog-reader-candidate1-stop-20261130.json` records the owned generator
and explains why the complete five-profile run is incomplete. Completed spike
and ramp observations remain in
`results/capacity-microservices-2026-11-30T11-34-56-070Z.json`.

Runtime observation continued to show substantial database CPU use, and statement
summaries showed expensive page/count work after eliminating the much larger
offset-join cost. MySQL's prior 1.5-core ceiling was raised to a bounded 3 cores,
with a 1-core request instead of 250m. The node CPU quota, all application
resources, MySQL's 1GiB memory ceiling and VPA Off selection remain unchanged.
The kernel quota `300000 100000` was verified after the StatefulSet rollout;
`results/mysql-cpu3-before-load-20261130.json` records the policy and starting
cgroup counters. This is a separate resource allocation change, not proof of
an architectural advantage.

Post-rollout smoke and 33 functional checks passed with cleanup
(`results/functional-2026-11-30T11-44-51-327Z.json`). A same-plan targeted spike
precedes the five-profile rerun and full service regression; outcomes are
recorded in `results/catalog-reader-cpu3-validation-index-20261130.json`.
For a future monolith comparison, use the same database CPU allocation.

## Subsequent candidates: preserve failed capacity results

The 3-core SQL allocation alone did not pass the unchanged spike:
`capacity-microservices-2026-11-30T11-45-33-805Z.json` records 28,086 peak
requests, zero HTTP failures, 7,914 drops and p95 3013.97ms. Kernel cgroup
counters showed no MySQL CPU throttling during this run. Gateway C2 compilation
was then tested separately; its spike was worse (22,253 requests, zero HTTP
failures, 13,747 drops, p95 3750.1ms) in
`capacity-microservices-2026-11-30T11-52-36-992Z.json`. That gateway flag was
reverted to C1 in both deployment definitions and the live deployment.

The separately tagged `catalog-pages-v2` reader returns the exact total and
bounded page rows in one SQL statement/snapshot, and uses a direct DTO query for
individual products. Standalone reads no longer open a physical transaction;
reads inside an existing JPA transaction retain the repository path, pending
managed writes and rollback behavior. Write transactions and cache eligibility/
TTL remain unchanged. All 21 product tests passed, including two additional
transaction/rollback checks; the unchanged other module reports bring the
available total to 87 (`catalog-v2-junit-verification-20261130.json`). Live smoke
and 33 functional checks passed with fixture cleanup in
`functional-2026-11-30T12-10-58-628Z.json`.

The v2 spike still failed: 31,370 requests, zero HTTP failures, 4,630 drops and
p95 2713.74ms in `capacity-microservices-2026-11-30T12-11-58-804Z.json`.
Baseline/recovery stages passed. Do not describe this as zero lost arrivals.
The later `capacity-microservices-2026-11-30T12-16-25-438Z.json` run collected
JFR recordings on one product and one gateway Pod for diagnosis; recording
overhead makes it a separate diagnostic run, not a final performance result.

## HPA target experiment (December 1)

The live 60% CPU target did not request the third product/gateway replicas until
after a sudden burst began. All five HPA manifests and the mode verifier now use
a 30% target; scale bounds remain 2–3, scale-up stabilization remains zero,
VPA remains Off, and requests/limits are unchanged. Live rollout and scaling-mode
verification passed. In the unchanged five-profile test, both busy Deployments
reached three ready Pods, and the large-page memory profile passed. However,
the sudden 600-RPS peak still dropped 7,502 arrivals at p95 3127.46ms; the
600-RPS ramp dropped 5,226 at p95 3110.19ms; the two 500-RPS waves exceeded the
1s p95 threshold; and the five-minute 300-RPS stage had two HTTP failures.
Overall: 211,322 sent, 2 failed, 12,778 dropped. The plan SHA256 is unchanged.
This target change alone therefore does not resolve burst capacity. The full
results and runtime samples are `CAPACITY_RESULTS_2026_11_30.md` and
`results/capacity-microservices-2026-12-01T07-42-46-360Z.json`.

## Follow-up: faster scale-up and burst connection capacity (December 1)

After the 30% experiment, all five HPA targets were set to 15%, and the
scale-up policy was changed to one additional Pod every five seconds. The local
controller-manager syncs every five seconds. Minimum/maximum remain 2/3 and all
VPAs remain Off. Product Hikari minimum idle was reduced to 8 while its maximum
stays 16. Gateway's fixed downstream pool was raised from 128 to 512
connections per Pod, with a 1,000ms acquisition timeout. The first live rollout
attempt failed because the timeout property expects a millisecond integer, not
`1000ms`; logs exposed the type mismatch, the manifest was corrected to `1000`,
and the gateway rollout then passed.

The full same-plan run after gateway changes completed, but did not meet the
zero-failure/drop/p95 criteria:
`results/capacity-microservices-2026-12-01T08-26-39-205Z.json` recorded two
connection resets and 817 drops; the ramp and waves passed, but spike latency
and sustained errors remained. A 600-RPS spike after gateway tuning delivered
all requests without errors or drops but had p95 1,221.65ms, over the 1,000ms
limit (`results/capacity-microservices-2026-12-01T09-03-05-180Z.json`).

Product catalog cache TTL was then raised from 30 seconds to five minutes.
Product update/delete handlers evict cached product records, and Redis uses an
all-keys LRU limit. The product image was rebuilt and rolled out. The subsequent
full five-profile run
(`results/capacity-microservices-2026-12-01T09-14-26-515Z.json`) still failed:
3,348 drops during the abrupt peak (p95 2,738ms), one reset during the second
500-RPS wave and one during five-minute sustained traffic. The large-page
profile passed; no OOM was observed. A later isolated spike
(`results/capacity-microservices-2026-12-01T10-14-58-884Z.json`) had zero HTTP
failures but 658 dropped arrivals and p95 1,845ms. It observed the gateway's
third Pod become ready during the peak; the product Pod was slower to become
ready. Thus faster HPA and a larger connection pool improved some outcomes but
have not achieved the requested zero-loss, sub-second burst target. Retain the
failed result files and do not describe the system as fully fixed.

## Redis-timeout experiment and CPU ceiling (December 1)

Product logs during the stress runs repeatedly reported cache `QueryTimeoutException`
and fell back to MySQL. Redis itself showed no evicted keys and only 1.21MiB
used at post-run inspection; sampled Redis CPU stayed below 0.06 cores. The
1-second Redis timeout experiment did not fix the problem: the spike
`results/capacity-microservices-2026-12-01T10-30-33-966Z.json` delivered 25,548
of 36,000 peak requests with zero HTTP errors but dropped 10,452 arrivals and
had p95 3,580ms. Cache timeout fallbacks remained in product logs. The experiment
was reverted, and the current product image uses the original 200ms Redis
timeouts with the five-minute catalog cache TTL.

During that run, sampled CPU peaked at 2.92 cores for product-service, 2.12 for
the gateway and 1.10 for MySQL, before counting the other services and system
work. The host has six physical cores. This indicates broad CPU contention on
the shared local node; it is not a Redis memory-ceiling or OOM finding. The
container CPU-throttling metric was unavailable, so kernel throttling is not
proven. Product-service unit tests then passed 21/21, and the final live HPA,
VPA-Off, rollout, Prometheus and HTTP connection-reuse smoke checks passed.
None of these results establishes zero dropped arrivals at the abrupt 600-RPS
peak. A larger CPU-capable node or a workload-aware warm spare would be needed
to test that objective without claiming unsupported capacity.
