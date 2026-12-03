# Local JVM memory and code cache

All five applications use a 128MiB maximum JIT code cache, set through
`-XX:ReservedCodeCacheSize=128m` in the Kubernetes and Compose environments.
The heap remains Xms32m/Xmx128m, with G1GC, C1 compilation and two visible
processors. G1 uses a 100ms pause target, which is not a hard bound. Pod memory
remains bounded independently of the JVM heap; native
memory, threads, metaspace, code cache and direct buffers also consume it.

This change follows the 2026-11-25 load run, where initial 100-RPS stages had
p95 1.59-2.51s and major collections labelled CodeCache GC Threshold reached
3.699s. Measured code-cache use peaked at 17.54MiB for gateway, 20.48MiB for
inventory, 22MiB for user, 22.51MiB for product and 23.28MiB for order, against
a 48MiB maximum. Thus the cache was not simply full.

OpenJDK's code-cache allocation heuristic can request collection when enough
code has been allocated since the last unloading cycle, before exhaustion.
Increasing the maximum changes this ratio-based trigger. It was not sufficient
on its own: SerialGC with the 128MiB cache passed the short twelve-stage run,
but a subsequent 120-second order test still had CodeCache GC Threshold major
pauses of 5.368s/4.329s, 15 failed requests and 1,809 generator drops. See the
[OpenJDK 21 implementation](https://github.com/openjdk/jdk21u/blob/master/src/hotspot/share/code/codeCache.cpp#L742).

The final policy also replaces SerialGC with G1. OpenJDK's
[G1 collection dispatch](https://github.com/openjdk/jdk21u/blob/master/src/hotspot/share/gc/g1/g1CollectedHeap.cpp#L1585)
treats the code-cache threshold cause as a concurrent collection request. The
first order-only G1 repeat completed 36,000 requests at 300 RPS for 120 seconds
with no failures or drops; p95 was 889.63ms. Other applications still used
SerialGC during that isolated order trial. Full-profile validation is separate.

The reservation is a maximum, not an instruction to commit all that RAM at
startup; Java documents the maximum and initial code-cache settings separately
in its [Java 21 launcher reference](https://docs.oracle.com/en/java/javase/21/docs/specs/man/java.html#advanced-jit-compiler-options-for-java).

HPA-only mode uses fixed 512MiB Pod limits, backend requests of 320MiB and a
gateway request of 256MiB. The larger reservation does not remove the Pod's
memory ceiling. Validate actual memory/code-cache use and restarts under load;
do not infer peak RSS by reading the heap cap alone. The existing memory-only
VPA mode, when explicitly enabled, does not change a running JVM's code-cache
or heap flags.

`Verify-Performance.ps1` checks the deployed code-cache and G1 settings and
verifies that each application's running JVM maps `/app/application.jsa`.
The historical
metrics helper now includes inventory and records code-cache use/max for all
five applications. Load tests keep diagnostics off during measurement and query
Prometheus afterward. These changes require rebuilt runtime images and a rolling
deployment, with no business-data migration.

Compose's five build definitions also use `scripts/Dockerfile.runtime`, matching
the Kubernetes packaging workflow. They consume the verified Maven JAR at
`services/<application>/target/<application>-0.0.1-SNAPSHOT.jar`; the older
per-service Dockerfiles do not produce the same CDS runtime. Build the modules
before `docker compose build`, or use the existing verified image workflow:

```powershell
./scripts/Finalize-Performance.ps1 -BuildChanged -BuildOnly -BuildServicesCsv 'product-service,inventory-service,user-service,order-service,api-gateway'
```

`BuildOnly` verifies, builds and loads images without updating deployments.

The canonical `scripts/Dockerfile.runtime` extracts the Spring Boot executable
JAR and builds a CDS archive with `spring.context.exit=onRefresh`. Training runs
with networking disabled, dummy credentials, no JDBC metadata access and no
business database. Runtime JVMs share archived class metadata from the image.
See the [Spring Boot CDS instructions](https://docs.spring.io/spring-boot/reference/packaging/aot-cache.html).
Product's two Pods used approximately 699MiB before and 601MiB after rollout;
a later ten-Pod snapshot changed from 2998MiB to 2554MiB (product already used
CDS in that second comparison). These are point-in-time observations, not peak
memory guarantees or controlled causal measurements.

The order readiness warmup now also exercises a bounded, nonempty user-history
query using an existing order's owner, when one exists. It reads only its own
database before readiness and performs no fixture writes or remote user calls.
The empty-database startup path remains supported. This addresses a cold query
path that remained slow after CDS; it does not hide work in periodic warmups.

HPA-only is currently selected: all five application VPA objects are removed.
Product and API Gateway keep three warm replicas; the other CPU HPAs range from
two to three. Fixed Deployment memory requests and limits
remain as Kubernetes resource budgets. Heap limits remain 128MiB: no application
OOM was established in the diagnostic run.
Increasing every Pod limit on this RAM-constrained host would not create host
memory. Revisit heap/native limits if measurements establish exhaustion, and
check node/host capacity alongside Pod metrics.

The separate MySQL StatefulSet did require additional headroom: cgroup usage
reached 795,779,072 bytes (about 759MiB) against its 805,306,368-byte (768MiB)
limit, with approximately 724MiB anonymous memory. Its request is now 768MiB
and limit 1GiB; the InnoDB buffer pool stays 256MiB and max connections 151.
This change does not enable VPA or enlarge every application heap. The sampled
OOM counters were zero; near-limit usage is a headroom concern, not proof that
OOM caused earlier transport failures.

The earlier [post-split result](../benchmarks/POST_SPLIT_LOAD_2026_11_25.md)
remains a failed latency run. Acceptance of the new configuration requires the
same twelve stages, zero HTTP failures/drops, p95 below one second in every
stage, consistency and fixture cleanup. HPA-only plus code-cache tuning changes
two factors relative to that combined-mode baseline; a comparison cannot assign
all differences solely to one of them.
