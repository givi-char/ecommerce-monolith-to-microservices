# Repeatable performance experiments

For the latest shared spike/ramp/wave/large-page/sustained profiles and RAM
collection, see [the comparison protocol](COMPARISON_PROTOCOL.md) and
[the retained broad-catalog stress results](CAPACITY_RESULTS_2026_11_30.md).
These profiles exercise many more page indices than the earlier five-page
catalog suite; their outcomes must be compared within the same workload.

Run from the repository root. The test is read-only; it does not create users,
orders, or stock changes. Seed the same products with IDs 1..HOT_SET in each
environment. Match page size, page order, response fields and authorization
requirements before comparing business operations.

```powershell
./benchmarks/Run-CatalogBenchmark.ps1 -Mode microservices -Workload list -Rate 30 -Duration 60s
./benchmarks/Run-CatalogBenchmark.ps1 -Mode microservices -Workload detail -Rate 100 -Duration 60s
./benchmarks/Run-CatalogBenchmark.ps1 -Mode monolith -BaseUrl http://host.docker.internal:8080 -Rate 30 -Duration 60s
./benchmarks/Run-CatalogBenchmark.ps1 -Profile spike -Rate 30
./benchmarks/Run-CatalogBenchmark.ps1 -Profile soak -Duration 15m -Rate 30
```

The runner uses the pinned k6 2.4.0 image outside the Kubernetes Pods. `catalog` is 80%
detail reads and 20% list reads; `list` and `detail` isolate their respective
paths. Arrival-rate executors keep offered traffic independent of response time.
The runner saves full summaries under `benchmarks/results/` even when a threshold
fails. The default thresholds are p95 < 500ms, HTTP failures < 1%, successful
checks > 99%, and no dropped iterations. These are initial experiment criteria,
not a demonstrated production capacity guarantee.

`HOT_SET=100` represents frequently accessed products; use a larger `-HotSet` for
less cache reuse. A setup phase warms up to 100 detail IDs. The summary includes
setup requests; use tagged Prometheus series or a separate cold run when
analyzing cache effects. The optimized profile caches the first five list pages
(up to 100 items each) for five seconds; product writes invalidate those pages.
Every detail and page response
is checked, so a fast error response cannot count as a successful result.

To isolate application performance from Windows/Minikube tunnel forwarding,
run the same k6 container in the Minikube container's network namespace:

```powershell
$gatewayIp = kubectl --context=minikube get service api-gateway -o jsonpath='{.spec.clusterIP}'
./benchmarks/Run-CatalogBenchmark.ps1 -Network container:minikube -BaseUrl "http://${gatewayIp}:8090" -Workload list -Rate 30
```

This still uses host CPU for the generator. Keep the generator placement and
limits identical for both architectures. Measure external tunnel performance
separately; a tunnel bottleneck is not an application architecture result.

## Fair comparison protocol

1. Preserve the legacy revision and record every application/image version.
2. Use identical database contents and an equivalent database connection budget.
3. Run one architecture at a time with the same **total** application CPU/RAM
   budget. Include the gateway and cache in the microservices budget.
4. Compare single replicas, equal-budget fixed replicas, then autoscaling as
   separate experiments. A monolith can also have replicas and an HPA.
5. Compare both unoptimized architectures first. Report cache/query optimizations
   separately; optionally apply equivalent optimizations to the monolith.
6. Repeat each steady load at least three times after warmup. Save p50/p95/p99,
   achieved RPS, failures, dropped iterations, CPU, RAM and DB waiting time.
7. Include burst and long-running tests, then test one-Pod failure and recovery.
8. A negative measured duration indicates an unstable VM clock. Discard that run.
   Likewise discard runs overlapping image builds, restarts, or node OOM recovery.

The first exploratory baseline during this session overlapped build activity and
a Minikube memory shortage and reported a negative minimum duration. It is
**invalid for an architectural or before/after comparison**.

No claim that microservices outperform the monolith should be made until this
protocol has been run against both systems.

For prepared catalog measurements, use the same parameters for both modes:

```powershell
./benchmarks/Run-PreparedCatalog.ps1 -Mode microservices -BaseUrl http://127.0.0.1:8090 -Rate 100 -WarmupSeconds 120 -Seconds 60
./benchmarks/Run-PreparedCatalog.ps1 -Mode monolith -BaseUrl http://127.0.0.1:8080 -Rate 100 -WarmupSeconds 120 -Seconds 60
```

The wrapper saves warmup data separately under `results/warmup`, then saves a
distinct measured run. Microservice readiness/counts must stabilize before
measurement starts. Warmup errors remain in the preparation metadata. This is
a steady-capacity experiment; cold start and autoscaling delays remain visible
in the separate timing test. The caller must enforce equal total CPU/RAM and
database/cache conditions and run one architecture at a time. Preparation metadata
explicitly records that resource parity has not been automatically verified.

## Native host fallback for unstable VM clocks

If Docker produces negative durations, the runner rejects the result. For local
steady tests, the dependency-free Node runner uses the host's monotonic clock:

```powershell
$env:BASE_URL = 'http://127.0.0.1:8090'
$env:RATE = '100'
$env:SECONDS = '60'
$env:WORKLOAD = 'catalog' # alternatively list or detail
$env:HOT_SET = '100'     # 15000 exercises a much larger working set
node benchmarks/catalog-native.mjs
```

It checks response bodies, bounds concurrency at 200, applies a 10s request
deadline, and counts missed arrival slots as dropped requests. Warmup is excluded
from its measurements. It saves p50/p95/p99, failures and actual RPS alongside
the requested rate. Use this same runner, warmup, resource budget and network
path for both architectures; do not compare native and Docker timings directly.

For a microservices-only REST-chain check with existing inventory for product 1:

```powershell
$env:WORKLOAD = 'inventory'
$env:HOT_SET = '1'
$env:RATE = '50'
$env:SECONDS = '30'
node benchmarks/catalog-native.mjs
```

This exercises gateway → product → inventory without changing stock. Its route
is different from the legacy monolith and should not be used as an equivalent
monolith comparison. Local results are recorded in [VERIFICATION.md](VERIFICATION.md).

## Sudden simultaneous users

The host-based spike runner avoids allocating thousands of k6 VU contexts in
the Docker VM. Its default scenario is 10 users for 30s, an immediate increase
to 1000 users for 120s, then 10 users for 360s to observe HPA scale-down:

```powershell
node benchmarks/spike-users-native.mjs
./benchmarks/Analyze-SpikeTest.ps1
```

Each user reads a product/detail page and waits one second. The peak user count
is not a promise of the same requests/second: slow responses lower throughput in
this closed-user model. The report includes actual RPS, HTTP concurrency, errors,
p50/p95/p99/max latency, and 15s Kubernetes/HPA snapshots. Requests have a 10s
deadline; the generator uses at most the configured number of sockets. It does
not log in, render HTML/assets, place orders or change stock.

For a smaller k6-based 10 -> 200 -> 10 experiment:

```powershell
./benchmarks/Run-SpikeTest.ps1 -PeakUsers 200
```

Environment variables for the native runner: `BASE_URL`, `BASELINE_USERS`,
`PEAK_USERS`, `BASELINE_SECONDS`, `SPIKE_SECONDS`, `RECOVERY_SECONDS`, `THINK_MS`,
and `HOT_SET`. Clear unrelated environment overrides before reproducing defaults.
Do not compare native and Docker-generated latency directly. See
[SPIKE_RESULTS.md](SPIKE_RESULTS.md) for the latest recorded larger experiment.

## Unplanned instance loss

```powershell
./scripts/Finalize-Performance.ps1 -FailoverOnly
```

Requires at least two ready product and gateway replicas. Each scenario offers
100 read-only catalog requests/second for 120 seconds and terminates one observed
application container through its runtime after about 20 seconds. Docker uses
SIGKILL; the CRI fallback stops with zero grace. Application preStop/graceful
shutdown is bypassed. The observed container ID, Pod UID, restart count, request
buckets and recovery snapshots are retained. The generator does not retry.

The generator has headroom for the offered rate through its ten-second deadline;
arrival lateness and concurrency drops are reported separately and remain test
failures. Diagnostic process spawning runs in a worker thread to avoid blocking
the HTTP scheduling loop. Existing production safe-GET retries remain enabled.
HPA and replica policy are not modified by the test. The wrapper checks rollout
recovery before returning, including when the measured test fails.

See [failover results](FAILOVER_RESULTS.md). This tests active/active container
loss, not a whole-node or whole-service outage, passive standby switching or an
unconditional guarantee against in-flight request loss.

## Time to add the third Pod

```powershell
./scripts/Finalize-Performance.ps1 -AutoscalingTestOnly
```

This runs each application's real read workload separately, starting from two
ready Pods. It observes HPA desired count and actual Pod readiness every five
seconds, reporting both delays from load start in `AUTOSCALING_TIMINGS.md`.
Load starts at 600 RPS for 120 seconds; a separate 1200 RPS attempt is used only
if the first workload did not request a third Pod. Manual scaling and synthetic
CPU loops are not used. Fixtures include authenticated user/profile and populated
order history reads; all fixture cleanup remains marker guarded.

Scaling verification and workload error/latency criteria are reported separately.
Sequential verification does not establish capacity for fifteen simultaneously
loaded JVMs on the local node.

## Complete local verification

```powershell
./scripts/Finalize-Performance.ps1 -NodeCpus 10
```

The optional CPU setting changes only the existing Minikube container quota and
checks Docker's available CPU count. It does not recreate the cluster or increase
RAM. Omit it to retain the existing quota. Record the same budget for a monolith
comparison; kubelet's advertised CPU count can differ from the actual cgroup quota.
The workflow deploys the configured images, applies the 15-second metrics setting,
runs the independent suite, then the full spike/recovery test and smoke checks.
Failed thresholds remain failures. JVM thread-dump diagnostics are opt-in with
`-Diagnostics` because collecting them during timed work can affect latency.
`-ServiceSuiteOnly` runs just the service suite; `-SkipServiceSuite` reuses the
latest service result while still requiring it to pass for final success.

Spike cluster snapshots include Minikube cgroup memory/CPU pressure and CPU
throttling counters. VM memory pressure is stored separately; `/proc/pressure`
inside the node describes the Docker VM, not just the Minikube cgroup.
