# Process crash and failover verification

Started: 2026-11-17T12:14:07.069Z. Finished: 2026-11-17T12:18:10.301Z.

Outcome: **FAILED or incomplete; inspect scenario evidence**.

Read-only catalog traffic: 100 requests/second for 120 seconds per scenario; abrupt runtime termination after approximately 20 seconds. The precise runtime command is recorded per scenario. No retries in the generator. Existing production GET retry policies remain enabled.

| Crashed application | Requests | Failures | Generator drops | p95 ms | p99 ms | Restarted container ready after s | Survivor observed ready |
|---|---:|---:|---:|---:|---:|---:|---|
| product-service | 11656 | 0 | 344 | 136.29 | 4485.30 | 44.88 | true |
| api-gateway | 12000 | 0 | 0 | 21.22 | 40.07 | 29.72 | true |

Recovery is sampled every five seconds, so the observed time is an upper sampled bound. Runtime termination restarts the container in the same Pod; this is not node failure, whole-service failure, graceful pod deletion, or a passive standby test. HPA is unchanged and can add replicas; all observed pod identities/counts are retained in the cluster timeline.

Failure counts are end-to-end client outcomes after configured production retries, not a claim that no backend attempt failed. Failed and dropped requests remain failures. Latency is reported separately from the zero-failure/recovery requirement.

Raw summary: benchmarks/results/failover-2026-11-17T12-14-07-061Z.json. Timeline: benchmarks/results/failover-2026-11-17T12-14-07-061Z-cluster.jsonl. Five-second request buckets, failures, restart counts and per-pod counters are in the raw evidence.
