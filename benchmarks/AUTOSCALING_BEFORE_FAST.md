# Automatic third-Pod timing verification

Started: 2026-11-17T12:43:05.513Z. Finished: 2026-11-17T13:04:36.721Z.

Scaling outcome: **ALL FIVE APPLICATIONS REACHED THREE READY PODS**.

Each application starts with two ready replicas. Real REST load runs sequentially for 120 seconds at 600 requests/second. A 1200 RPS retry is used only if the first workload never requested a third Pod. HPA remains enabled; no manual scaling or synthetic CPU stress is used. User/order workloads use isolated authenticated fixtures.

| Application | Offered RPS | Third requested after s | Third ready after s | Max observed CPU/request | Requests | HTTP failures | Generator drops | Load p95 ms |
|---|---:|---:|---:|---:|---:|---:|---:|---:|
| product-service | 600 | 65.47 | 115.41 | 567% | 42132 | 2455 | 29868 | 10001.97 |
| inventory-service | 600 | 18.55 | 43.59 | 474% | 60180 | 0 | 11820 | 3726.71 |
| user-service | 600 | 20.59 | 60.61 | 421% | 34927 | 488 | 37073 | 7684.84 |
| order-service | 600 | 21.67 | 66.59 | 495% | 29968 | 115 | 42032 | 7376.01 |
| api-gateway | 600 | 28.05 | 122.43 | 248% | 34806 | 43 | 37194 | 7853.17 |

Returned to two ready replicas on every application after the load: true.

Timings are sampled approximately every five seconds from the emitted load-start timestamp; they are first observations, not exact internal controller timestamps. CPU percentages are relative to each Pod request (250m), not the whole node. A requested replica is not ready capacity. Scaling success does not imply latency/error thresholds passed; failed and dropped requests remain visible above.

This sequential test does not establish capacity for all fifteen application Pods under simultaneous peak load. Fixtures and temporary direct-service routes are cleaned by the service-suite wrapper.

Raw summary: benchmarks/results/autoscaling-2026-11-17T12-43-05-500Z.json. Timeline: benchmarks/results/autoscaling-2026-11-17T12-43-05-500Z-cluster.jsonl. Individual load results and logs are referenced in the raw summary.
