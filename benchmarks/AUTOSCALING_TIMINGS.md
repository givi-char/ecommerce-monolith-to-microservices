# Automatic third-Pod timing verification

Started: 2026-12-02T12:43:12.301Z. Finished: 2026-12-02T13:04:54.041Z.

Scaling outcome: **ALL 5 REQUESTED APPLICATIONS REACHED THREE READY PODS**.

Each application starts with two ready replicas. Real REST load runs sequentially for 120 seconds at 600 requests/second. A 1200 RPS retry is used only if the first workload never requested a third Pod. HPA remains enabled; no manual scaling or synthetic CPU stress is used. Product and gateway may scale to five replicas; other applications may scale to three. User/order workloads use isolated authenticated fixtures.

| Application | Offered RPS | Third requested after s | Third ready after s | Max observed CPU/request | Requests | HTTP failures | Generator drops | Load p95 ms |
|---|---:|---:|---:|---:|---:|---:|---:|---:|
| product-service | 600 | 13.88 | 39.03 | 631% | 72000 | 0 | 0 | 138.68 |
| inventory-service | 600 | 21.87 | 32.10 | 465% | 72000 | 0 | 0 | 27.78 |
| user-service | 600 | 6.55 | 21.63 | 347% | 72000 | 0 | 0 | 12.35 |
| order-service | 600 | 7.75 | 22.76 | 690% | 72000 | 0 | 0 | 1388.24 |
| api-gateway | 600 | 23.16 | 43.25 | 369% | 67473 | 0 | 4527 | 2480.31 |

Returned to two ready replicas on every application after the load: true.

Timings are sampled approximately every five seconds from the emitted load-start timestamp; they are first observations, not exact internal controller timestamps. CPU percentages are relative to each Pod request (250m), not the whole node. A requested replica is not ready capacity. Scaling success does not imply latency/error thresholds passed; failed and dropped requests remain visible above.

This sequential test does not establish capacity for all fifteen application Pods under simultaneous peak load. Fixtures and temporary direct-service routes are cleaned by the service-suite wrapper.

Raw summary: benchmarks/results/autoscaling-2026-12-02T12-43-12-299Z.json. Timeline: benchmarks/results/autoscaling-2026-12-02T12-43-12-299Z-cluster.jsonl. Individual load results and logs are referenced in the raw summary.
