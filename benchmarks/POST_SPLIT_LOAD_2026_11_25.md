# Post-split load verification

Run started 2026-11-25 at 11:47:35 UTC, with HPA + memory VPA and the four
independent service databases active. Application configuration was not changed
during measurement. JVM diagnostics/thread dumps were disabled during the run;
Prometheus history was queried afterward.

**Result: completed, but failed the existing latency threshold.** All 60,600
measured requests completed successfully, with zero generator drops. Eight of
twelve stages passed; four initial 100-RPS stages exceeded p95 < 1000ms.

| Workload | p95 at 100 RPS, ms | p95 at 300 RPS, ms | HTTP failures / drops |
|---|---:|---:|---:|
| Product | 1586.18 | 19.05 | 0 / 0 |
| Inventory | 2166.57 | 11.03 | 0 / 0 |
| User profile | 2512.00 | 9.50 | 0 / 0 |
| Order history | 1872.28 | 42.30 | 0 / 0 |
| Gateway/catalog | 123.49 | 51.28 | 0 / 0 |

Each read stage lasted 30 seconds: 3,000 requests at 100 RPS or 9,000 at 300 RPS.
Login and checkout each ran at 10 RPS for 30 seconds (300 requests): p95 was
198.13ms and 92.67ms respectively, with zero failures/drops. Stock was 99,699
against 301 fixture orders, exactly matching expected stock. All five recovery/
idempotency fault checks passed. Marked fixture cleanup completed successfully;
temporary benchmark Services and HAProxy container were removed.

These are sequential deployment workloads, not five services at 300 RPS
simultaneously, a concurrent-user capacity limit, or a resource-matched monolith
comparison. Writes use direct service benchmark routes; gateway/catalog is
tested separately. Zero failures here does not establish zero failures at any
higher load or in a longer soak run.

## Delay investigation

Prometheus recorded major MarkSweepCompact GC pauses labelled
`cause="CodeCache GC Threshold"` on the affected backends:

| Application | Maximum observed GC pause, seconds |
|---|---:|
| Product | 3.024 |
| Inventory | 3.699 |
| User | 3.393 |
| Order | 2.447 |
| Gateway | 1.061 |

The pauses coincide with high server response times on the same Pods. For
example, user GC/HTTP maxima were 3.393/3.415 seconds and product 3.024/3.035
seconds. This strongly implicates JVM code-cache-related collection in the
initial stalls. It is not evidence of a failed HTTP request or a MySQL outage.
Sampled SQL pending connections were zero for product/user/order; order SQL
acquisition nevertheless reached 1.023s, so sampled pool metrics do not rule out
every brief wait. GC pauses can also inflate wall-clock SQL timing.

Current application flags include SerialGC, TieredStopAtLevel=1,
ReservedCodeCacheSize=48m and heap bounds Xms32m/Xmx128m. Memory-only VPA does
not change these JVM caps. Next work should measure code-cache occupancy,
adjust the JVM code-cache/GC configuration within the host memory budget and
repeat the unchanged twelve-stage workload. No JVM tuning was applied in this
test invocation and no latency remediation is claimed.

## Autoscaling and final state

HPA events recorded increases to three replicas and additional Pod creation for
all five applications. The captured events are not precise third-Pod readiness
timings. All five returned to two ready replicas after load decreased; final
HTTP/Redis/monitoring/database-policy smoke passed. The captured remaining
application Pods had zero container restarts. Mode remains Both.

Evidence under `results/`:

- `services-2026-11-25T11-47-35-999Z.json`: twelve stages, live runtime
  configuration, consistency, fault checks and fixtureCleanupCompleted=true.
- `post-split-load-verification.log`: execution and benchmark route cleanup.
- `latency-evidence-2026-11-25T11-56-16-632Z.json`: historical JVM/SQL/CPU metrics.
- `post-split-load-inventory-gc.json`: inventory GC history, queried separately.
- `post-split-load-health.log`, `post-split-load-pods.json`,
  `post-split-load-events.json`: post-run health, Pod state and scaling events.

The health snapshot still showed user at three replicas during stabilization;
a subsequent direct observation confirmed all five at two. The original
latency failures and all raw evidence are retained.
