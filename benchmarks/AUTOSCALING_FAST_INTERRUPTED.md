# Automatic third-Pod timing verification

Started: 2026-11-17T13:45:57.461Z. Finished: 2026-11-17T13:58:06.373Z.

Scaling outcome: **NOT ALL APPLICATIONS VERIFIED**.

Each application starts with two ready replicas. Real REST load runs sequentially for 120 seconds at 600 requests/second. A 1200 RPS retry is used only if the first workload never requested a third Pod. HPA remains enabled; no manual scaling or synthetic CPU stress is used. User/order workloads use isolated authenticated fixtures.

| Application | Offered RPS | Third requested after s | Third ready after s | Max observed CPU/request | Requests | HTTP failures | Generator drops | Load p95 ms |
|---|---:|---:|---:|---:|---:|---:|---:|---:|
| product-service | 600 | not observed | not observed | unknown% | n/a | n/a | n/a | n/a |
| inventory-service | 600 | 7.13 | 137.19 | 713% | 47294 | 21 | 24706 | 4057.79 |
| user-service | 600 | 20.55 | 45.67 | 705% | 62831 | 0 | 9169 | 3374.75 |
| order-service | 600 | not observed | not observed | unknown% | n/a | n/a | n/a | n/a |
| api-gateway | 600 | not observed | not observed | unknown% | n/a | n/a | n/a | n/a |

Returned to two ready replicas on every application after the load: true.

Timings are sampled approximately every five seconds from the emitted load-start timestamp; they are first observations, not exact internal controller timestamps. CPU percentages are relative to each Pod request (250m), not the whole node. A requested replica is not ready capacity. Scaling success does not imply latency/error thresholds passed; failed and dropped requests remain visible above.

This sequential test does not establish capacity for all fifteen application Pods under simultaneous peak load. Fixtures and temporary direct-service routes are cleaned by the service-suite wrapper.

Raw summary: benchmarks/results/autoscaling-2026-11-17T13-45-57-452Z.json. Timeline: benchmarks/results/autoscaling-2026-11-17T13-45-57-452Z-cluster.jsonl. Individual load results and logs are referenced in the raw summary.
