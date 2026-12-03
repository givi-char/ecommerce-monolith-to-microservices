# Load failure investigation, 2026-11-20

Historical policy and results below are retained. The one-request Tomcat policy
was subsequently replaced with [bounded connection reuse](../docs/HTTP_CONNECTIONS.md).
See [current verification](CURRENT_STATUS.md) for the deployed profile.

## Retained failures

- `results/services-2026-11-20T08-01-52-363Z.json`: one login reset and
  222 checkout deadlines. The run did not complete its final consistency check;
  fixture cleanup completed. This remains a failed experiment.
- `results/services-2026-11-20T10-13-07-051Z.json`: original twelve stages,
  60,600 requests, one login ECONNRESET, zero generator drops. Checkout was
  300/300 successful, p95 110.45 ms, maximum 238.27 ms; consistency and cleanup
  passed. The login reset took 5.50 ms and happened 15.31 seconds into login.
  This remains a failed complete-suite verification.
- An isolated preceding login/checkout replay
  (`results/services-2026-11-20T10-10-14-237Z.json`) completed 600/600 requests
  successfully, but one checkout took 9.71 seconds. A good p95 alone does not
  establish absence of stalls. Its first SQL observer had a shell-quoting bug;
  those observer errors are retained and are not SQL lock evidence.

## Evidence and limits

Actual cgroup CPU quotas on user/order/inventory Pods were `200000 100000`
(two cores), matching their Pod specs after VPA resizing. No CPU ownership
conflict was observed. The VPA verifier now checks the canary's actual kernel
CPU quota as well as its resource specification.

The complete diagnostic replay recorded no persistent SQL lock chain; sampled
transactions were short. SQL text, credentials and user data are not collected.
Snapshots are periodic, so a missed short lock is possible. The earlier failing
run logged pool waits of 23-25 seconds despite a configured two-second acquisition
timeout; pool exhaustion alone does not identify what stalled the running work.

During the diagnostic replay, Windows free physical RAM reached approximately
400 MiB. Linux global memory PSI rose above 10% some / 7% full, with swap in use.
The node showed page reclaim and major faults. This is evidence of memory/I/O
pressure, not proof that every historical timeout has one cause. The laptop's
other applications were left running. More replicas cannot create host memory.

The repeatable short login reset coincided with user-service scale-down in the
cluster event timeline. Guest and host wall clocks differ, so event timestamps
must not be interpreted as exact host latency measurements. The connection was
reused through a NodePort; Kubernetes chooses an endpoint for the TCP connection,
so a persistent connection can remain bound to a Pod being removed.

## Change under validation

Both the public edge and the direct service benchmark now use
`option http-server-close`: client keep-alive remains available, while every
backend request opens a fresh Service connection. This avoids pinning later
requests to a terminating Pod and distributes new requests across current
endpoints. POST retries remain disabled; a failed mutation is never silently
replayed to make the counters pass. Connect/response deadlines, request rates,
the 1000-inflight cap and all zero-error/p95 test thresholds are unchanged.

HAProxy configurations validated on the project's Docker network before the
edge was recreated. The first validation outside that network could not resolve
`minikube`; it was an observer environment failure, not a valid config check.

The same connection lifetime policy is deployed for the four Tomcat services via
`SERVER_TOMCAT_MAX_KEEP_ALIVE_REQUESTS=1` in Kubernetes and Compose. This covers
gateway-to-service and service-to-service calls too; changing only the direct
benchmark proxy would leave the public login/checkout path exposed to the same
connection retirement race. It trades extra TCP handshakes for predictable
endpoint selection in this local HTTP/1.1 Service topology. It is not a universal
recommendation for every cluster; throughput is remeasured with this setting.

Reference: [Spring Boot Tomcat properties](https://docs.spring.io/spring-boot/4.1/appendix/application-properties/index.html#application-properties.server.server.tomcat.max-keep-alive-requests).

Reference: [HAProxy connection mode documentation](https://www.haproxy.com/documentation/haproxy-configuration-manual/latest/#4-option%20http-server-close).

The benchmark runner also normalizes Docker Compose progress messages on Windows
PowerShell and checks actual process exit codes. Cleanup still attempts to delete
its benchmark Services even if Compose teardown fails. Optional `-WriteSeconds`
extends login/checkout duration; its default remains the original 30 seconds.
Diagnostic output uses a distinct `runtime-*` prefix so service-result discovery
does not confuse observer snapshots with measured suite results.

## Verification

The edge-only diagnostic replay (`services-2026-11-20T10-22-00-192Z.json`) had
60,600 requests, zero failures/drops, stock/order consistency and cleanup passed.
Login p95 was 173.12 ms, checkout 94.09 ms. Gateway 300 RPS p95 was 1142.21 ms,
so this is still a failed latency verification, not a final pass.

The four-service rollout and post-rollout smoke passed. Actual HTTP response
headers on all four Tomcat backends contain `Connection: close`; health, HPA
bounds, Redis and monitoring checks passed. Source:
`results/connection-lifecycle-deploy.log`.

The full original twelve-stage replay without diagnostics after the complete
connection change (`services-2026-11-20T10-33-20-735Z.json`) completed 60,600
requests with zero HTTP failures/drops and correct stock/order consistency and
cleanup. Login p95 was 193.24 ms; checkout 110.10 ms. It still failed latency:
the first user-profile 100 RPS stage had p95 1711.55 ms, falling to 13.16 ms in
the following 300 RPS stage; order-history similarly went from 1555.84 ms to
34.26 ms. Gateway 300 RPS p95 was 137.70 ms. This remains a failed suite.

The existing readiness code warmed empty-result queries and JWT/password work,
but not the successful authenticated profile HTTP path. A follow-up user-service
warmup reads one existing active account over loopback before readiness, without
changing it, creating a refresh token, logging credentials, or retaining response
bodies. Empty databases are supported. New tests check successful read-only
warmup, refusal to become ready on HTTP 503, and the empty-database case. All
18 user-service tests passed. Order readiness now initializes JSON codecs for
page responses, including an in-memory non-empty order DTO when the database is
empty; it performs no business writes.

User image `load-v10` and order `load-v9` built/verified and rolled out. Latest
module reports total 71 tests with no failures/errors/skips; user 18, order 20
(including the two real-MySQL concurrency tests), product 15, inventory 11,
gateway 7. Only the changed user/order modules were rebuilt in this follow-up.
Source: `results/connection-remediation-test-counts.json`.

The post-warmup original suite (`services-2026-11-20T11-14-39-658Z.json`, no
diagnostics) completed 60,600 requests, zero failures/drops, correct consistency
and cleanup. First user-profile p95 fell to 12.09 ms and first order-history to
40.34 ms. However later order-history 300 RPS p95 was 1381.17 ms and gateway
300 RPS p95 1211.77 ms: this remains a latency failure. Login p95 172.86 ms and
checkout 150.11 ms, both 300/300 successful. Do not declare the complete task done.

Read-only historical Prometheus investigation is prepared in
`benchmarks/latency-evidence.mjs`. On continuation at 16:53 local, Docker Desktop
was off and the old API endpoint refused connections; Docker was started hidden
and the existing Minikube profile is being recovered on API port 64618. No cluster
deletion/recreation or unrelated process termination was requested/performed.

## CPU burst follow-up

Read-only historical metrics are retained in
`results/latency-evidence-2026-11-20T12-55-46-688Z.json`. During the stalled window,
order SQL acquisition reached 807 ms with 17 pending connections; observed GC
maxima were below 300 ms. The CFS metrics endpoint did not expose throttling
counters, so those could not be inferred from missing Prometheus series.

A targeted 300 RPS / 120-second order-history diagnostic replay completed 36,000
requests with zero failures/drops, correct consistency and cleanup, but p95
1826.33 ms. Source: `results/order-latency-diagnostic.log`; raw cgroups/SQL/pressure:
`results/runtime-2026-11-20T13-03-54-990Z-diagnostics.json`. An existing order Pod
was throttled in approximately 12% of measured quota periods despite averaging
about 0.91 cores. Container `throttled_usec` is accumulated scheduler accounting,
not client-visible downtime; do not add the container and parent Pod counters.
No app memory-limit/OOM event was recorded in those observations. SQL snapshots
showed short transactions without a persistent lock chain.

The application templates now omit CPU limits while retaining 250m CPU requests,
HPA min2/max3, ActiveProcessorCount=2, bounded RAM and memory-only VPA. Compose
application CPU caps are aligned. Node CPU budget remains ten cores. This allows
short use of spare CPU without changing HPA's request denominator. Verifiers now
check this policy and VPA verifies the actual production kernel quota is `max`.
Reference: [Kubernetes CPU limits and throttling](https://kubernetes.io/docs/concepts/workloads/pods/).

The first rollout timed out at user-service; that deployment subsequently reached
two updated/ready replicas. Continuation on Nov 25 resumes the remaining four
applications. Full post-policy load and VPA verification remain pending; earlier
successful HTTP counters are not proof that the latency threshold now passes.
Do not declare the earlier 222-checkout-timeout scenario resolved from the good
isolated replay alone. No unlimited capacity, simultaneous fifteen-Pod peak,
node/database HA or resource-matched monolith comparison is established here.
