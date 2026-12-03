# Sudden-load test: 1000 virtual users

Started (UTC): 2026-11-17T11:28:05.299Z. Finished snapshot (UTC): 2026-11-17T11:36:40.191Z.

Outcome: **FAILED or interrupted: inspect per-phase results**.

Workload: 10 -> 1000 -> 10 simultaneous API clients; each waits 1000ms after a response. 80% product details / 20% product pages, working set 15000 products.

These are virtual API users, not full browser sessions, logins, or checkout. No product, order, or inventory writes are performed. Requests/second are measured separately from the number of users.

| Phase | Target users | Requests | Failures | Mean RPS | p50 ms | p95 ms | p99 ms | Maximum ms |
|---|---:|---:|---:|---:|---:|---:|---:|---:|
| baseline | 10 | 302 | 0 | 9.76 | 17.08 | 138.43 | 556.45 | 811.53 |
| spike | 1000 | 45303 | 9 | 373.18 | 1,521.05 | 3,472.19 | 4,649.22 | 10,009.78 |
| recovery | 10 | 3519 | 0 | 9.75 | 9.38 | 24.24 | 46.88 | 2,209.84 |

Observed peak: 1000 active users; 998 simultaneous in-flight HTTP requests, including connections being established.

Thresholds were set before the run: zero failures in each phase, p95 below 500ms in baseline/recovery and below 1000ms during the spike. Maximum and p99 latency remain visible even when p95 passes.

## Kubernetes scaling timeline

| Application | Initial desired | Maximum desired | Final ready | First scale-up s | First additional ready Pod s | Return to initial desired s | Maximum CPU / request |
|---|---:|---:|---:|---:|---:|---:|---:|
| api-gateway | 2 | 3 | 2 | 78.2 | 167.8 | 227.5 | 270% |
| product-service | 2 | 3 | 2 | 48.0 | 182.5 | 242.4 | 383% |
| inventory-service | 2 | 2 | 1 | not increased | not observed | not observed | 366% |
| user-service | 2 | 2 | 1 | not increased | not observed | not observed | 43% |
| order-service | 2 | 2 | 1 | not increased | not observed | not observed | 403% |

CPU utilization is relative to each Pod CPU request (250m), not a percentage of the whole node. For example 300% means approximately 750m CPU per Pod. HPA bounds are recorded in cluster snapshots for current runs. An application already at its configured maximum cannot scale further.

Times are seconds from monitor start, sampled approximately every 15 seconds. A higher desired count does not mean an additional Pod is ready yet. Readiness and scale-down must be evaluated separately. Initial counts are recorded above; partially completed historical experiments are not directly comparable baselines.

## Sampled node resources

Maximum sampled Minikube cgroup memory during the spike: 5.43 GiB.
CPU throttling occurred in 98.57% of 1115 quota accounting periods between the first and last spike resource samples. This is a fraction of periods, not a percentage of wall-clock stall time.
Node PSI and VM PSI are separate fields in the raw snapshots; missing/failed diagnostic samples do not count as zero pressure. These snapshots are sampled observations, not a guarantee that every brief resource peak was captured.

[Grafana for this test window](http://127.0.0.1:3000/d/ecommerce-performance/ecommerce-performance?from=1794914885299&to=1794915400191)

Raw summary: spike-native-2026-11-17T11-28-03-434Z.json. Cluster samples: spike-native-2026-11-17T11-28-03-434Z-cluster.jsonl. Files are retained locally under benchmarks/results/.

Entry URL: http://127.0.0.1:8090. This test does not establish superiority over a monolith. A comparison needs the same generator, workload, resource budget and network path for both architectures.
