# Performance verification — 2026-11-16

These are local workload checks, not a measured comparison with the monolith or
a claim of maximum production capacity.

## Environment

- Five Java 21 applications, `performance` profile, local `performance-v1` images.
- Minikube Docker container: 6 CPU quota and 7GiB RAM limit.
- Application CPU request 250m / limit 1 core per Pod; HPA range 2–3 per app.
- Shared MySQL 8.0.46 with the existing 15,000-product dataset.
- Hikari maximum 8 connections per business-service Pod.
- Redis browsing cache, 30s TTL, disposable LRU data.
- Prometheus/Grafana running inside the cluster; load generators outside Pods.

The old Minikube container had only 2 CPU and about 3.6GiB RAM despite larger
Kubernetes-advertised resources. Initial runs overlapping builds/node recovery
are excluded. Some old k6 1.0 timing samples were negative and are also excluded.
The checked-in runner now pins k6 2.4.0 and rejects negative durations.

## Automated Java verification

All five Maven builds succeeded. Seven tests passed:

- Catalog context startup.
- A two-item page with distinct category/brand relationships uses at most two
  prepared SQL statements, including its count query.
- Repeated cached details avoid SQL; fresh order lookups read a changed DB price.
- A committed product update invalidates the cached detail.
- Inventory HTTP mutations are not retried after a server error.
- A slow inventory HTTP response has a bounded client wait.
- Order product lookups explicitly request `fresh=true`.

## Read-only load checks

| Generator / workload | Offered rate | Measurement window | Measured requests | Failed / dropped | p95 | p99 | Maximum |
|---|---:|---:|---:|---:|---:|---:|---:|
| Native host, 80% details / 20% pages, 100-product hot set | 100/s | 60s | 6,000 | 0 / 0 | 54.39ms | 93.04ms | 3,452.02ms |
| k6 2.4, 80% details / 20% pages, 15,000-product working set | 100/s | 60s | 6,000 + 100 warmup | 0 / 0 | 49.87ms | 82.14ms | 17,151.57ms* |
| Native host, gateway → product → inventory, product 1 | 50/s | 30s | 1,500 | 0 / 0 | 82.30ms | 124.57ms | 417.26ms |

Native measurements exclude warmup and use the Windows host's monotonic clock.
The k6 run uses the Minikube container network to exclude Windows tunnel overhead;
its global HTTP statistics include warmup. Do not directly compare these two
engines/network paths as an architecture comparison.

*The k6 maximum includes warmup and an unusually long timing outlier. The native
run also has a multi-second outlier. Passing p95/error thresholds does not prove
absence of tail-latency problems. Repeat cold/warm and longer soak experiments
before setting a strict latency SLO. One later inventory smoke request returned
504; 20 repeated requests and the subsequent 1,500-request inventory test all
returned 200, so a persistent cause was not reproduced.

Raw summaries remain in the local ignored `benchmarks/results/` directory:

- `microservices-catalog-native-2026-11-16T10-15-48-143Z.json`
- `microservices-catalog-20261116-142240.json`
- `microservices-inventory-native-2026-11-16T10-58-13-536Z.json`

## Runtime checks

- Shared Redis cache hits increased across repeated gateway requests.
- With Redis temporarily scaled to zero, product reads still returned HTTP 200
  from MySQL; Redis was restored to one ready Pod immediately afterward.
- An oversized product page (`size=10000`) returned HTTP 400.
- All application Pods are scraped on private management port 9091.
- Kubelet resource metrics provide labeled per-Pod CPU/memory series; cAdvisor
  is also scraped for runtime/node statistics.
- Grafana's provisioned dashboard has ten panels and is available locally.
- All five HPAs receive CPU metrics. Product scaled to three during testing and
  returned to two after the stabilization window.

## Remaining experimental work

Run the unchanged monolith and microservices separately under equivalent total
CPU/RAM, database and connection budgets. Repeat each workload at least three
times, then run burst, soak and failure-recovery tests. Report gateway/cache cost
and separate architecture effects from SQL/cache optimization effects.
