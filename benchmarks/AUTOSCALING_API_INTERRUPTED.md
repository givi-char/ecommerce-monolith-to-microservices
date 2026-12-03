# Automatic third-Pod timing verification

Started: 2026-11-18T05:56:16.453Z. Finished: 2026-11-18T05:56:34.547Z.

Scaling outcome: **NOT ALL APPLICATIONS VERIFIED**.

Each application starts with two ready replicas. Real REST load runs sequentially for 120 seconds at 600 requests/second. A 1200 RPS retry is used only if the first workload never requested a third Pod. HPA remains enabled; no manual scaling or synthetic CPU stress is used. User/order workloads use isolated authenticated fixtures.

| Application | Offered RPS | Third requested after s | Third ready after s | Max observed CPU/request | Requests | HTTP failures | Generator drops | Load p95 ms |
|---|---:|---:|---:|---:|---:|---:|---:|---:|

Returned to two ready replicas on every application after the load: false.

Timings are sampled approximately every five seconds from the emitted load-start timestamp; they are first observations, not exact internal controller timestamps. CPU percentages are relative to each Pod request (250m), not the whole node. A requested replica is not ready capacity. Scaling success does not imply latency/error thresholds passed; failed and dropped requests remain visible above.

This sequential test does not establish capacity for all fifteen application Pods under simultaneous peak load. Fixtures and temporary direct-service routes are cleaned by the service-suite wrapper.

Raw summary: benchmarks/results/autoscaling-2026-11-18T05-56-16-435Z.json. Timeline: benchmarks/results/autoscaling-2026-11-18T05-56-16-435Z-cluster.jsonl. Individual load results and logs are referenced in the raw summary.

Run error: Command failed: kubectl --context=minikube --request-timeout=5s -n default get deployments -o json
E1118 09:56:22.267770   36676 memcache.go:265] "Unhandled Error" err="couldn't get current server API group list: Get \"https://127.0.0.1:59219/api?timeout=5s\": context deadline exceeded (Client.Timeout exceeded while awaiting headers)"

