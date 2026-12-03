# Repeatable capacity and memory experiments

The profiles in `comparison-profiles.json` are shared by the microservice and
legacy adapters. They use the same deterministic request sequence, seed,
product IDs, pagination, offered rate, request deadline, concurrency ceiling,
arrival-lateness rule and zero-error/zero-drop/p95-under-1000ms requirement.
Incorrect response bodies fail even when their HTTP status is 200.

| Profile | Offered load | Purpose |
|---|---|---|
| database-detail | 100 RPS 20s → 300 RPS 30s → 600 RPS 45s → 100 RPS 60s | Product detail reads with `fresh=true` to bypass the microservice product cache and stress the database-backed read path |
| spike | 50 RPS 20s → 600 RPS 60s → 50 RPS 90s | Sudden arrivals, HPA and recovery |
| ramp | 100 RPS 20s → 300 RPS 30s → 600 RPS 45s → 100 RPS 60s | Locate capacity boundary |
| waves | 100/500/100/500/100 RPS for 20/30/30/30/60s | Repeated bursts and recovery |
| memory-pages | 20 RPS 20s (20 items) → 50 RPS 120s (100 items) → 20 RPS 60s (20 items) | Real serialization/query/heap pressure |
| sustained-mix | 300 RPS for 300s | Sustained throughput, RAM/GC trend |

Here **mixed catalog** means 80% detail and 20% page reads; it does not mean
login/registration/checkout. Pagination rotates across the whole 15,000-product
dataset, including deep offsets. It deliberately differs from the earlier
service suite, which repeatedly reads five cacheable page indices. These are
different workloads; do not attribute their different outcomes to a regression
or architecture alone. Payload bytes are recorded to detect differences between
the legacy and new response representations.

`database-detail` uses the same `/api/v1/products/{id}?fresh=true` URL on both
architectures. The microservice treats `fresh=true` as a cache-bypass read; the
legacy controller ignores the extra query parameter and performs its ordinary
detail lookup. Report this separately from the cacheable mixed-catalog run.

RAM pressure comes from real 100-item API responses, not an artificial allocation
loop, removed limits or a forced OOM. Existing data is read only. VPA stays Off;
HPA and declared memory/CPU policies are not changed by the runner. A failed
phase remains failed; later recovery traffic does not hide earlier failures.
This is a five-minute sustained experiment, not proof of long-term leak absence.

## Commands

From the repository root:

```powershell
./benchmarks/Run-ComparisonCapacity.ps1 -Mode microservices
```

For the later, separately running monolith with equivalent data:

```powershell
./benchmarks/Run-ComparisonCapacity.ps1 -Mode monolith -BaseUrl 'http://127.0.0.1:8080'
```

For a single identical profile on either architecture:

```powershell
./benchmarks/Run-ComparisonCapacity.ps1 -Mode microservices -Profiles spike
./benchmarks/Run-ComparisonCapacity.ps1 -Mode monolith -BaseUrl 'http://127.0.0.1:8080' -Profiles spike
```

The legacy adapter unwraps `data`; it does not change the URLs or request mix.
The default profile order is database-detail, ramp, spike, waves, memory-pages, sustained-mix.
The three initial API contract checks are unmeasured and recorded. There are no
hidden warmup waits or resets between the measured phases. Later profiles inherit
the earlier profiles' warmed JVM/cache state; repeat this order on both systems.
No claim of a cold process start is made for the already running local cluster.

## Measurements and acceptance

The host monotonic clock measures HTTP latency. Suspend/clock discontinuities
invalidate a run. The wrapper checks Docker/host clock alignment for the
microservice experiment; final correlation drift is also checked. Offered
arrivals remain independent of server response speed. The generator itself
performs no retries; production GET recovery policy remains enabled and must
be recorded for both deployments. Stage transitions do not drain or pause the
generator, so overload may legitimately carry into the recovery phase.

Each stage records planned/sent/failed/dropped counts, status codes, response
bytes, p50/p95/p99/max and ten-second scheduled-arrival cohorts. A request completing
late stays in its arrival stage/cohort. A stage passes only when every planned
arrival is accounted for, HTTP/body failures and drops are zero, and p95 < 1000ms.
Rates are not counts of simultaneously active users, and these deployment tests
do not establish single-Pod capacity.

Kubernetes readiness/HPA/VPA/restart observations run in a worker every five
seconds. Prometheus RAM, CPU, heap, GC and SQL-pool histories are queried after
load, with fifteen-second samples. Observed RAM peaks are not exact instantaneous
peaks. Container working set and Java heap are separate measures. Application
total RAM is summed at matching timestamps before taking the maximum; individual
Pod maxima must not be summed as if they occurred simultaneously. MySQL and
Redis are retained separately. New OOM terminations are distinguished from the
earlier deliberate process-crash tests.

The microservice collector requires existing Prometheus instrumentation. The
monolith HTTP adapter is ready, but a monolith resource collector/scrape target
and its deployment budget still need to be configured before a RAM/CPU comparison.
Do not treat absent monolith memory samples as zero consumption.

The runner also requires at least 1.5GiB of free host RAM before sending
traffic. During a run it stops scheduling new arrivals below 1GiB, drains
already-started requests, and records the environment interruption and unsent
arrivals. Such a run is incomplete and cannot pass; rerun only after host
memory has recovered.

## Before claiming an architectural advantage

The catalog remediation changes the local shared MySQL CPU request/limit to
1/3 cores while retaining its 1GiB memory limit. The original baseline used a
1.5-core SQL limit. Record this change separately and use the same database
budget for the later monolith; it is not an architecture-only change.

Run the architectures separately. Match **total** CPU/RAM ceilings, including
gateway/cache, database placement/budget/data, DTO fields/response bytes, query
and cache policy, retries and generator placement. Record fixed-replica and
autoscaling experiments separately: a monolith can also be replicated and use
HPA. Preserve the legacy baseline, then compare equivalent optimized policies
as a separate experiment. Microservice-only optimizations are not proof that
decomposition itself caused an improvement.

Record the same preparation/JIT/cache state, profile order and plan SHA256.
Repeat each comparison at least three times and retain all failures, not just
the best run. Compare latency/error/drop behavior together with CPU, RAM and
replica histories. The runner deliberately records `resourceParityVerified:false`
until that deployment-level check is actually performed. No monolith performance
result or superiority claim is produced merely by preparing these commands.
