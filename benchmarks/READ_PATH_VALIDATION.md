# Read-path and availability validation, 2026-11-18

The current configuration retains two active replicas per application and a
CPU-driven maximum of three. This work does **not** establish uninterrupted
operation under the tested peak load.

## Changes

- Product v7: shared Redis page cache, five-second TTL, first five pages up to
  100 items; keys include sorting. Product writes invalidate cached pages after
  commit. Fresh product lookup for checkout continues to bypass browsing caches.
- Inventory v4 and order v5: explicit reusable JPQL for repeated stock and order
  history reads. Tests cover query-plan reuse and correct pagination totals.
- Order v6: exhausted SQL connection acquisition returns 503 with a generic
  response and Retry-After, instead of an unexpected 500. Unrelated transaction
  failures retain their original error behavior. This does not increase SQL
  capacity. Existing proxies retry safe GETs only; POST checkout is not replayed.
- Five PodDisruptionBudgets retain at least one ready instance during voluntary
  evictions. They do not protect against common-node failure, direct deletion,
  HPA scale-down or a shared MySQL/Redis outage. Rolling updates retain their
  independent zero-unavailable strategy.
- The benchmark now checks every temporary route before mutating fixtures,
and records incomplete runs and cleanup status explicitly. After ambiguous
write timeouts it also allows a bounded 30-second drain before cleanup;
client disconnection does not cancel an already executing server transaction.

## Measured load result

Raw source: `results/services-2026-11-18T10-32-34-268Z.json`.
Console: `results/read-path-service-validation-repeat.log`.
This run used product v7, inventory v4, order **v5**, user v7 and gateway v4;
it predates the order v6 error-response change.

All twelve stages ran: 58,421 HTTP attempts, 647 failures and 2,179 scheduled
arrivals missed by the generator. Six stages passed zero errors, zero drops and
p95 below one second; six failed. See [the full table](SERVICE_RESULTS.md).
Login had 48 timeouts; checkout had 300 timeouts. Final stock/order consistency
could not be verified because its inventory probe also timed out. Preparatory
stock fault checks all passed, and fixture cleanup reported completion; neither
fact substitutes for the missing final consistency check. A subsequent SQL
audit found nine journal rows written after cleanup for fixture product 15034.
Those nine rows were removed only after confirming the fixture product was
absent. The final journal count was zero; the fixture product, inventory,
users and orders were also absent. This cleanup is not proof that failed
checkout requests had no side effects before cleanup.

Order v6 then passed twelve order tests, including HTTP exception-resolution
tests. Across all services the current Surefire reports contain 40 tests with
zero failures/errors. Deployment completed and final smoke verification passed:
all five deployments at two ready replicas, HPA min two/max three, matching
disruption budgets, Redis detail/page cache hits, product-to-inventory REST and
healthy application/kubelet monitoring. Log:
`results/database-availability-deploy.log`. No repeat peak-load success is
claimed for order v6.

An earlier attempt stopped before timed load at the fixture stock-increase
request's ten-second deadline. Its log is
`results/read-path-service-validation.log`. The failed attempt is preserved.

## Diagnosed limits

During this run, order-service exhausted its eight-connection pool: acquisition
timed out after 2066ms with eight active connections and eleven waiters.
Evidence: `results/read-path-order-primary.log`. Product logs also showed Redis
timeouts with database fallback.

Diagnostic snapshots during the run observed approximately 0.4–0.5 GiB free
Windows RAM. VM-wide memory pressure full/avg10 rose from 8.46% to 35.24%, and
I/O pressure was also elevated. These are Linux PSI stall measurements, not
heap usage percentages. A later snapshot had no cgroup OOM kills. These shared
resource stalls are a material confounder; attributing every timeout solely to
an application defect or declaring microservices superior would be unsupported.
Read-only diagnostics were taken during this exploratory run, so repeat final
measurements without diagnostic commands once the environment is stable.

The earlier fast-HPA timing test reached three ready Pods on all five services
in 37–70 seconds, but predates these read optimizations. Its failures and drops
remain visible in [the timing report](AUTOSCALING_TIMINGS.md). Faster controller
decisions do not remove JVM initialization time or create physical capacity.

## Required before final thesis measurements

1. Provide free physical memory and VM headroom for all fifteen JVMs plus MySQL,
   Redis, Kubernetes, monitoring and the generator. Validate concurrent peak
   capacity on a stable environment before repeating stronger spikes.
2. Resolve VM/host clock discrepancies and investigate impossible CPU readings;
   a clock offset alone has not been proven to cause the CPU anomaly.
3. Repeat the unchanged service, stock-consistency, sudden-load and crash tests.
   Retain zero HTTP errors, zero dropped arrivals and the original latency limits.
4. For protection against machine failure, use separate worker nodes and address
   the single MySQL/Redis instances. All current application replicas share one
   Minikube node.
5. Compare architectures with equal total resources, warmup, data and cache
   policy. Report query/cache improvements separately from decomposition effects.

The final read-only clock audit at 2026-11-18T11:06:59Z measured the VM about
22.14 seconds ahead of Windows, with a 0.174-second query round trip. It failed
the two-second audit threshold. No clock correction or global WSL restart was
attempted in this audit. Raw evidence: `results/runtime-clock.json` and
`results/final-clock-audit.log`. Node syntax checks, changed PowerShell script
parsing and `git diff --check` also completed without errors.
