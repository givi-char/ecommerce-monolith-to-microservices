# Sudden-load test: 1000 virtual users

Started (UTC): 2026-11-16T11:38:41.571Z. Finished snapshot (UTC): 2026-11-16T11:47:13.632Z.

Outcome: **FAILED or interrupted: inspect per-phase results**.

Workload: 10 -> 1000 -> 10 simultaneous API clients; each waits 1000ms after a response. 80% product details / 20% product pages, working set 15000 products.

These are virtual API users, not full browser sessions, logins, or checkout. No product, order, or inventory writes are performed. Requests/second are measured separately from the number of users.

| Phase | Target users | Requests | Failures | Mean RPS | p50 ms | p95 ms | p99 ms | Maximum ms |
|---|---:|---:|---:|---:|---:|---:|---:|---:|
| baseline | 10 | 294 | 0 | 9.74 | 30.46 | 75.72 | 86.19 | 95.04 |
| spike | 1000 | 89609 | 31122 | 743.52 | 99.80 | 1,271.60 | 2,059.58 | 10,026.27 |
| recovery | 10 | 3428 | 0 | 9.51 | 41.22 | 75.77 | 90.32 | 507.22 |

Observed peak: 1000 active users; 990 simultaneous in-flight HTTP requests, including connections being established.

Thresholds were set before the run: failure rate below 1% in each phase, p95 below 500ms in baseline/recovery and below 1000ms during the spike. Maximum and p99 latency remain visible even when p95 passes.

## Kubernetes scaling timeline

| Application | Initial desired | Maximum desired | Final ready | First scale-up, seconds from monitor start | Maximum CPU / request |
|---|---:|---:|---:|---:|---:|
| api-gateway | 2 | 3 | 3 | 120.7 | 173% |
| product-service | 3 | 3 | 3 | not increased | 340% |
| inventory-service | 2 | 2 | 2 | not increased | 2% |
| user-service | 2 | 2 | 2 | not increased | 3% |
| order-service | 2 | 2 | 2 | not increased | 3% |

CPU utilization is relative to each Pod CPU request (250m), not a percentage of the whole node. For example 300% means approximately 750m CPU per Pod. All application HPAs retain their existing maximum of three replicas. An application already at three when the test starts cannot scale further.

Initial resources can include replicas left warm by the earlier 200-user experiment. That experiment was intentionally interrupted when the requested peak increased to 1000; its partial results are not a completed recovery test or a directly comparable latency baseline.

[Grafana for this test window](http://127.0.0.1:3000/d/ecommerce-performance/ecommerce-performance?from=1794829121571&to=1794829633632)

Raw summary: spike-native-2026-11-16T11-38-41-346Z.json. Cluster samples: spike-native-2026-11-16T11-38-41-346Z-cluster.jsonl. Files are retained locally under benchmarks/results/.

This test does not establish superiority over a monolith. It uses a single native host generator through the local gateway tunnel. A comparison needs the same generator, workload, resource budget and network path for both architectures.
