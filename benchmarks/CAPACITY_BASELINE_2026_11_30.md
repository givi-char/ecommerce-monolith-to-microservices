# Broader capacity and RAM experiments

Source: `benchmarks\results\capacity-microservices-2026-11-30T10-35-28-680Z.json`. Started: 2026-11-30T10:35:28.680Z. Finished: 2026-11-30T10:52:14.888Z.
Resources: `benchmarks\results\capacity-microservices-2026-11-30T10-35-28-680Z-resources.json`. Plan SHA256: `c8bd86408c300c79bbbfb6f3f779614b5121fa18142833af3cf74b55efe9a909`.

Execution completed: **true**. All workload criteria passed: **false**.
Observed requests: 103670; failed: 10910; generator drops: 120430; planned: 224100.

These are deployment results through the public ingress. The generator never retries. Every stage requires zero HTTP/body failures, zero dropped arrivals and p95 below 1000ms.

## Request outcomes

| Profile | Stage | Offered RPS | Seconds | Page size | Planned | Sent | Failed | Dropped | p95 ms | p99 ms | Maximum ms | Passed |
|---|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---|
| spike | baseline | 50 | 20 | 20 | 1000 | 1000 | 0 | 0 | 21 | 30.24 | 42.22 | true |
| spike | sudden-peak | 600 | 60 | 20 | 36000 | 8313 | 1033 | 27687 | 10,000.92 | 10,010.07 | 10,015.29 | false |
| spike | recovery | 50 | 90 | 20 | 4500 | 4500 | 20 | 0 | 6,739.87 | 8,884 | 10,006.8 | false |
| ramp | baseline | 100 | 20 | 20 | 2000 | 2000 | 0 | 0 | 36.42 | 51.44 | 70 | true |
| ramp | medium | 300 | 30 | 20 | 9000 | 4813 | 394 | 4187 | 9,397.64 | 10,006.09 | 10,018.93 | false |
| ramp | high | 600 | 45 | 20 | 27000 | 6496 | 121 | 20504 | 8,802.07 | 9,801.37 | 10,017.54 | false |
| ramp | recovery | 100 | 60 | 20 | 6000 | 5999 | 0 | 1 | 4,458.77 | 5,904.58 | 7,081.95 | false |
| waves | baseline | 100 | 20 | 20 | 2000 | 2000 | 0 | 0 | 28.82 | 44.63 | 60.34 | true |
| waves | peak-1 | 500 | 30 | 20 | 15000 | 4979 | 159 | 10021 | 9,166.89 | 10,001.64 | 10,015.15 | false |
| waves | dip | 100 | 30 | 20 | 3000 | 2953 | 9 | 47 | 8,179.4 | 9,380.18 | 10,014.5 | false |
| waves | peak-2 | 500 | 30 | 20 | 15000 | 5559 | 37 | 9441 | 8,500.4 | 9,613.91 | 10,013.9 | false |
| waves | recovery | 100 | 60 | 20 | 6000 | 5996 | 13 | 4 | 6,110.44 | 7,202.56 | 10,013.39 | false |
| memory-pages | baseline | 20 | 20 | 20 | 400 | 400 | 0 | 0 | 33.46 | 44.03 | 50.49 | true |
| memory-pages | large-pages | 50 | 120 | 100 | 6000 | 6000 | 5060 | 0 | 10,013.69 | 10,015.42 | 10,024.69 | false |
| memory-pages | recovery | 20 | 60 | 20 | 1200 | 1200 | 227 | 0 | 10,004.25 | 10,012.95 | 10,015.42 | false |
| sustained-mix | steady-five-minutes | 300 | 300 | 20 | 90000 | 41462 | 3837 | 48538 | 9,592.92 | 10,007.24 | 10,018.24 | false |

## Memory and runtime observations

Memory history available: **true**. All collected metric checks: **false**.
Working-set samples are fifteen seconds apart. Application totals sum concurrent Pod samples; these are observed peaks, not exact instantaneous maxima. Java heap is a separate measure.

| Profile | Observed peak total application RAM, MiB | Highest application Pod working set, MiB |
|---|---:|---:|
| spike | 3,047.02 | 345.04 |
| ramp | 3,251.7 | 328.87 |
| waves | 3,246.86 | 327.22 |
| memory-pages | 3,066 | 325.02 |
| sustained-mix | 3,259.07 | 325.16 |

Runtime MySQL resource policy: `{"limits":{"cpu":"1500m","memory":"1Gi"},"requests":{"cpu":"250m","memory":"768Mi"}}`.
Largest observed MySQL CPU rate: 1.51 cores. Largest reported MySQL throttling rate: not available throttled seconds/second.
Largest observed product SQL-pool pending count: 18. Largest reported product GC pause window: 78ms.
Largest product heap-used sample: 95.36MiB; reported heap maximum: 128MiB.
New OOM terminations observed in five-second snapshots: 0; matching OOM events: 0. Earlier deliberate SIGKILL restarts do not count as new memory failures.

Unavailable/incomplete resource evidence: cpuThrottling: no samples.

## Replica observations

| Application | Lowest ready | Highest ready | Highest desired |
|---|---:|---:|---:|
| product-service | 2 | 3 | 3 |
| inventory-service | 2 | 2 | 2 |
| user-service | 2 | 2 | 2 |
| order-service | 2 | 2 | 2 |
| api-gateway | 2 | 3 | 3 |

## Interpretation and reuse

The broader catalog rotates pages over the entire 15,000-product dataset, including deep offsets. The earlier successful twelve-stage suite repeatedly requested five cacheable page indices. Those are different workloads. Failed broader stages do not erase the earlier result, and the earlier result does not establish capacity for these stages.
This experiment records overload and recovery rather than changing application limits mid-run. RAM pressure, SQL-pool waiting, CPU saturation/throttling and GC must be considered together; request timeouts alone do not establish a RAM shortage. Exact query costs require query-plan/slow-query analysis before assigning a single root cause.
Mixed catalog means 80% detail reads and 20% page reads. Registration/login/checkout and browser assets are not part of these new profiles; earlier functional/write checks remain separate.
A monolith adapter and the same profile plan are ready, but no monolith load result or equal-resource verification was performed here. Do not claim architectural superiority from these microservice-only measurements. Follow [the comparison protocol](COMPARISON_PROTOCOL.md) for matched CPU/RAM/data/cache/retry/preparation conditions and repeated runs.
