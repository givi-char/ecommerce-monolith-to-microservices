# Performance profile and local monitoring

Deploy the verified application images, Redis, and the monitoring stack:

```powershell
./scripts/Deploy-Performance.ps1
```

Run the repeatable endpoint/cache/metrics smoke check after deployment:

```powershell
./scripts/Verify-Performance.ps1
```

Prerequisites: Docker Desktop, the existing Minikube cluster, initialized MySQL,
and the existing `ecommerce-secrets` Secret. The script runs Maven verification
for each application, builds runtime images using the tags in `k8s/`, loads them
into Minikube, and applies the manifests. It does not migrate or reset MySQL.
Runtime images default to a percentage heap; the Kubernetes and Compose performance
configuration overrides this with an explicit 128 MiB heap to reserve native memory.

Open separate terminals for local dashboards:

```powershell
kubectl --context=minikube -n monitoring port-forward service/grafana 3000:3000
kubectl --context=minikube -n monitoring port-forward service/prometheus 9090:9090
```

- Grafana: http://127.0.0.1:3000/d/ecommerce-performance
- Prometheus: http://127.0.0.1:9090/targets

Grafana has anonymous **Viewer** access for this local-only setup. Both Services
are ClusterIP; do not expose these development dashboards publicly. Prometheus
retains up to 24h/512MB of local, ephemeral data. Export experiment summaries
before deleting monitoring Pods. No external metrics service is required.

Application metrics are served on internal port 9091, which is not published by
the application Services or the gateway routes. Prometheus discovers new Pods
automatically. The dashboard includes request rates, p95 latency, 5xx errors,
container CPU/memory, scraped JVM count, Hikari active/waiting connections,
cache hits and JVM pauses. Readiness checks database availability; liveness
checks process health, so a temporary database outage does not cause restart loops.

## Runtime bounds

Application pods use explicit 128 MiB heaps with G1 and two reported processors,
with bounded metaspace, code cache and direct memory. Business services request
320 MiB RAM; gateway requests 256 MiB. All application memory limits are 512 MiB.
The whole-node memory budget matters: five independent HPAs can otherwise fill
the node with JVMs and cause paging stalls even before an OOM kill occurs.

- Hikari in Kubernetes: product uses 16 maximum/warm connections per Pod,
  user uses 12, inventory/order use 8. 2s acquisition
  timeout. At the configured maxima (three Pods per business service),
  this allows at most 132 application DB
  connections, plus any monolith, migration or administrator connections.
- Servlet services in Kubernetes use 32 worker threads. Accept queue
  100, 512 connections. Application CPU limits are 2 cores per Pod, including
  gateway, to reduce startup throttling. The total Minikube quota remains 10 cores;
  per-Pod limits are not extra physical CPU capacity.
- REST clients: pooled 64 total / 32 per route; 1s connect, 500ms pool acquisition,
  3s response timeout; automatic HTTP retries disabled for stock correctness.
- Gateway: fixed upstream pool of 128, 500ms pool acquisition and 5s response
  timeout, with connections recycled after 30s. A single retry is allowed only
  for GET on 502/503/504; POST and application 500 responses are not retried.
  If route retries exhaust a TCP connection refusal, the gateway returns 503
  rather than a misleading application 500. The existing edge retry can then
  retry a GET; it does not replay a POST or rewrite committed responses.
  Bounded waits prevent indefinite accumulation, but do not remove an
  upstream bottleneck or guarantee exactly-once writes.
- Product pages: maximum 100 items. SQL fetch graphs load to-one category/brand
  relationships with the page; order item collections use batch fetching rather
  than a collection join that would paginate in memory.

These are conservative starting values for the local machine, not universal
optimal settings. Tune from the measurements rather than only increasing pools.

## Cache behavior

Product details, category and brand reads use shared Redis with a 30s TTL.
The first five product pages (up to 100 items each, keyed by page, size and sort)
use a five-second TTL. Inventory and order state are not cached. Entries use the
`catalog:v1:` prefix. Service-managed product writes invalidate page lists;
updates/deletes also evict the affected detail after transaction commit. Writes
through the legacy monolith or direct SQL become visible after TTL expiry.

Order-service always sends `fresh=true` when looking up a product, bypassing the
browsing cache for current price/status checks. Redis failures fall back to SQL
with a bounded 200ms cache timeout. Redis is disposable cache data, uses LRU
eviction and does not persist application records. The cache uses Java DTO
serialization and must remain a trusted internal service; clear/version its
prefix if incompatible DTO versions are introduced.

Cache advice executes before transaction advice: a cache hit does not start a
database transaction, and a cache miss releases the SQL transaction before the
Redis write. A regression test verifies ten cache hits acquire no transactions.

Order stock operations now use persistent idempotency records and a durable
compensation journal; ambiguous responses are retried only with their operation
key. Legacy unkeyed mutations are not automatically retried. See
[resilience verification](../benchmarks/RESILIENCE.md).

See [verification results](../benchmarks/VERIFICATION.md) for measured workload
results and known limits, including observed tail-latency outliers.

## Capacity

Every application retains two active Pods and can grow to three. Ten minimum
application Pods request 3072MiB RAM; fifteen maximum replicas request 4608MiB.
Actual JVM/native usage can exceed requests; the per-service ceiling does not
establish that fifteen simultaneously loaded JVMs fit the local machine.
Redis and monitoring request another 320MiB, MySQL requests 256MiB, and Kubernetes system Pods
need additional memory. Minikube must not have a smaller Docker cgroup limit
than this budget. During verification its old ~3.6GiB limit was raised to 7GiB
inside Docker's existing ~7.15GiB VM allocation, without restarting Docker.
Its CPU quota was initially raised from 2 to 6 cores. A subsequent spike recorded
CPU throttling in 98.57% of sampled quota accounting periods at six cores; that
is not a percentage of wall-clock stall time. The latest verification profile
uses 10 cores within the existing 12-core Docker VM, applied explicitly with
`./scripts/Finalize-Performance.ps1 -NodeCpus 10` (or the same option on the deploy
script). The helper checks Docker capacity and leaves RAM and cluster data intact.
These are machine-local settings; manifests do not automatically resize a
node's Docker container. Check `docker inspect minikube` and `cpu.max` when reproducing results.
On smaller machines reduce replica counts or use a larger node; HPA cannot
create node capacity.
