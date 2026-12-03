# Process crash and failover verification

Started: 2026-11-17T12:20:56.199Z. Finished: 2026-11-17T12:25:00.542Z.

Outcome: **FAILED or incomplete; inspect scenario evidence**.

Read-only catalog traffic: 100 requests/second for 120 seconds per scenario; abrupt runtime termination after approximately 20 seconds. The precise runtime command is recorded per scenario. No retries in the generator. Existing production GET retry policies remain enabled.

Generator capacity: 1200 in-flight requests, with the original 10-second request deadline and 200ms arrival lateness limit. Failed and missed requests still fail the test.

| Crashed application | Requests | Failures | Generator drops | p95 ms | p99 ms | Restarted container ready after s | Survivor observed ready |
|---|---:|---:|---:|---:|---:|---:|---|
| product-service | 11999 | 1 | 1 | 39.13 | 103.18 | 49.78 | true |
| api-gateway | 11988 | 0 | 12 | 36.76 | 70.66 | 39.53 | true |

Recovery is sampled every five seconds, so the observed time is an upper sampled bound. Runtime termination restarts the container in the same Pod; this is not node failure, whole-service failure, graceful pod deletion, or a passive standby test. HPA is unchanged and can add replicas; all observed pod identities/counts are retained in the cluster timeline.

Failure counts are end-to-end client outcomes after configured production retries, not a claim that no backend attempt failed. Failed and dropped requests remain failures. Latency is reported separately from the zero-failure/recovery requirement.

Raw summary: benchmarks/results/failover-2026-11-17T12-20-56-187Z.json. Timeline: benchmarks/results/failover-2026-11-17T12-20-56-187Z-cluster.jsonl. Five-second request buckets, failures, restart counts and per-pod counters are in the raw evidence.
