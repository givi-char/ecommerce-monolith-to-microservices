# Stability remediation and 1,000-user burst result

## Changes applied

- Raised the HAProxy edge backend connection cap from 128 to 512. The previous cap caused a large HAProxy queue and was restricting concurrent requests before gateway replicas could serve them.
- Increased Product Service and API Gateway HPA scale-down stabilization from 60 to 300 seconds. The hot services keep added capacity during the post-spike recovery window. Both still start at two replicas and scale up to five; other application HPAs remain at two to three.
- Made application readiness and liveness probes more tolerant of short scheduling and CPU delays, so a brief probe timeout does not quickly remove a healthy Pod from Service endpoints.
- Raised MySQL `max_connections` from 151 to 200. At maximum HPA sizes, the configured application connection pools can request up to 164 connections, before administrative headroom.
- Raised the API Gateway downstream response timeout from five to nine seconds. The external load-test request timeout remains ten seconds.

## Verification workload

The read-only k6 scenario sent 10 virtual users at baseline, ramped to 1,000 in one second, held the peak for 120 seconds, and returned to 10 users for 360 seconds. It used the HAProxy edge address, with 80% product detail and 20% paginated product reads across a 15,000-product working set. This is an API-client test, not a full browser or checkout workload.

## Final result

| Phase | Requests | Failed | Failure rate | p95 | p99 |
|---|---:|---:|---:|---:|---:|
| Baseline | 305 | 0 | 0% | 57.5 ms | 86.3 ms |
| 1,000-user peak | 57,878 | 0 | 0% | 2,570.7 ms | 3,322.1 ms |
| Recovery | 3,808 | 0 | 0% | 623.7 ms | 1,161.9 ms |

Total: **61,991 successful HTTP requests, zero failed requests** in this run. The peak phase averaged approximately 482 requests/second over its 120-second hold.

The previous run, before these changes, had 118 failures out of 30,178 peak requests (0.391%) and 450 failures out of 1,653 recovery requests (27.22%). Its p95 was 3.22 seconds at peak and 9.78 seconds in recovery. The final run therefore removed the observed failures and substantially improved recovery, while peak p95 improved to 2.57 seconds.

## Scaling observations and remaining limit

Product Service and API Gateway each scaled from two to five desired replicas. The first scale-up was observed at 47 seconds from monitor start; the first additional Gateway Pod was Ready at 78 seconds and the first additional Product Pod at 94 seconds. Both services returned to two Ready replicas by 512 seconds. The monitor starts before the 30-second baseline, so scale-up began about 17 seconds into the peak ramp.

The configured latency thresholds did **not** pass: peak p95 remains above the 1-second target, and recovery p95 remains above the 500-ms target. There were zero failed HTTP requests, but the results do not establish sub-second behavior at 1,000 users. More compute or application-level profiling/optimization is needed to lower the peak response time; reactive HPA cannot make new Pods Ready instantly.

HPA verification and the service performance smoke check passed after rollout. At the end of the run all five application deployments returned to two Ready Pods, and MySQL returned to Ready.

Raw summary: [spike-users-20261202-174923.json](results/spike-users-20261202-174923.json). Cluster timeline: [spike-users-20261202-174923-cluster.jsonl](results/spike-users-20261202-174923-cluster.jsonl).
