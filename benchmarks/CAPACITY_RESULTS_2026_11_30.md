# Broader capacity and RAM experiments

Source: `benchmarks\results\capacity-microservices-2026-12-01T12-57-29-876Z.json`. Started: 2026-12-01T12:57:29.876Z. Finished: 2026-12-01T13:14:05.875Z.
Resources: `benchmarks\results\capacity-microservices-2026-12-01T12-57-29-876Z-resources.json`. Plan SHA256: `1ba83f3517bc8f15b6edf6bf2e04d281ae8a9f48a1901969c2a0a58c9405b99a`.

Execution completed: **true**. All workload criteria passed: **true**.
Observed requests: 224100; failed: 0; generator drops: 0; planned: 224100.

These are deployment results through the public ingress. The generator never retries. Every stage requires zero HTTP/body failures, zero dropped arrivals and p95 below 1000ms.

## Request outcomes

| Profile | Stage | Offered RPS | Seconds | Page size | Planned | Sent | Failed | Dropped | p95 ms | p99 ms | Maximum ms | Passed |
|---|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---|
| spike | baseline | 50 | 20 | 20 | 1000 | 1000 | 0 | 0 | 12.29 | 20.36 | 101.51 | true |
| spike | sudden-peak | 600 | 60 | 20 | 36000 | 36000 | 0 | 0 | 710.03 | 856.16 | 1,106.94 | true |
| spike | recovery | 50 | 90 | 20 | 4500 | 4500 | 0 | 0 | 14.72 | 26.59 | 128.52 | true |
| ramp | baseline | 100 | 20 | 20 | 2000 | 2000 | 0 | 0 | 14.4 | 39.04 | 107.81 | true |
| ramp | medium | 300 | 30 | 20 | 9000 | 9000 | 0 | 0 | 20.5 | 63.5 | 192.77 | true |
| ramp | high | 600 | 45 | 20 | 27000 | 27000 | 0 | 0 | 605.97 | 1,034.68 | 1,509.87 | true |
| ramp | recovery | 100 | 60 | 20 | 6000 | 6000 | 0 | 0 | 15.96 | 27.78 | 120.09 | true |
| waves | baseline | 100 | 20 | 20 | 2000 | 2000 | 0 | 0 | 14.39 | 25.35 | 116.55 | true |
| waves | peak-1 | 500 | 30 | 20 | 15000 | 15000 | 0 | 0 | 607.04 | 801.7 | 1,122.04 | true |
| waves | dip | 100 | 30 | 20 | 3000 | 3000 | 0 | 0 | 16.2 | 30.02 | 157.71 | true |
| waves | peak-2 | 500 | 30 | 20 | 15000 | 15000 | 0 | 0 | 126.5 | 261.24 | 566.84 | true |
| waves | recovery | 100 | 60 | 20 | 6000 | 6000 | 0 | 0 | 14.96 | 26.61 | 105.84 | true |
| memory-pages | baseline | 20 | 20 | 20 | 400 | 400 | 0 | 0 | 15.08 | 20.18 | 63.33 | true |
| memory-pages | large-pages | 50 | 120 | 100 | 6000 | 6000 | 0 | 0 | 23.03 | 66.79 | 412.01 | true |
| memory-pages | recovery | 20 | 60 | 20 | 1200 | 1200 | 0 | 0 | 18.69 | 27.29 | 95.94 | true |
| sustained-mix | steady-five-minutes | 300 | 300 | 20 | 90000 | 90000 | 0 | 0 | 21.95 | 107.4 | 476.63 | true |

## Memory and runtime observations

Memory history available: **true**. All collected metric checks: **true**.
Working-set samples are fifteen seconds apart. Application totals sum concurrent Pod samples; these are observed peaks, not exact instantaneous maxima. Java heap is a separate measure.

| Profile | Observed peak total application RAM, MiB | Highest application Pod working set, MiB |
|---|---:|---:|
| spike | 3,115.3 | 325.25 |
| ramp | 3,107.69 | 325.09 |
| waves | 3,099.51 | 325.45 |
| memory-pages | 3,105.56 | 325.23 |
| sustained-mix | 3,108.58 | 325.56 |

Runtime MySQL resource policy: `{"limits":{"cpu":"3","memory":"1Gi"},"requests":{"cpu":"1","memory":"768Mi"}}`.
Largest observed MySQL CPU rate: 1.19 cores. Largest reported MySQL throttling rate: 0 throttled seconds/second.
Largest observed product SQL-pool pending count: 1. Largest reported product GC pause window: 91ms.
Largest product heap-used sample: 99.45MiB; reported heap maximum: 128MiB.
New OOM terminations observed in five-second snapshots: 0; matching OOM events: 0. Earlier deliberate SIGKILL restarts do not count as new memory failures.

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
