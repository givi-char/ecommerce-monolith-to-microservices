# Remaining latency investigation

The HPA-only load acceptance is still unresolved. Five application VPAs remain
Off; application HPA bounds remain 2..3. MySQL retains its verified 1GiB cap.
No client deadline, failure criterion or POST retry policy has been relaxed.

## Rejected runtime experiment

The C1-only diagnostic baseline at 300 RPS for 120 seconds
(`results/services-2026-11-26T13-55-29-949Z.json`) completed consistency and
fixture cleanup, but sent only 30,051 requests, with 186 HTTP failures and
5,949 generator drops; p95 was 5542.22ms. Its 27 resource observations had no
observer errors and no sampled SQL lock waits. Host free RAM reached 361MiB.
CPU pressure was high during load; this is not proof that a single code path
or memory exhaustion explains every stall. Diagnostics can perturb latency.

Allowing full C2 tiered compilation on order/user was tested with otherwise
unchanged JVM limits. The diagnostic repeat
(`results/services-2026-11-26T13-59-53-779Z.json`) worsened: 23,356 requests,
588 HTTP failures, 12,644 drops, p95 8288.73ms. The experiment was rejected,
and both manifests and live Deployments were restored to C1-only mode.
See [Java's tiered compilation description](https://docs.oracle.com/en/java/javase/21/vm/java-hotspot-virtual-machine-performance-enhancements.html).

## Timing and administrative connection failure

A subsequent JFR diagnostic workload had an explicit timing-continuity failure
of approximately 47.8 minutes, followed by a stalled JDBC fixture cleanup.
Its incomplete raw result is retained under `results/services-2026-11-26T14-08-27-*.json`;
it must not be reported as a capacity measurement. Docker API 500 responses and
Kubernetes TLS handshake timeouts were observed during recovery. Several Pods
restarted after the interruption; these are not established application OOMs.

The fixture connection previously had no network timeout, and the Node caller
had no process deadline. `Benchmark-Fixture.java` now sets a 5-second connect
timeout, 15-second socket timeout and TCP keepalive. The service-suite fixture
subprocesses have a separate 45-second maximum. Failed cleanup remains
explicitly marked false until independently recovered; data-marker checks and
transaction rollback behavior are retained. These administrative timeouts do
not change timed HTTP requests or make a failing load stage pass.

The regression test starts a local TCP listener that deliberately never sends
a MySQL greeting. It verifies that the JDBC child exits by its own timeout,
before the outer process limit, without contacting any real database. This and
the five timing-continuity tests passed (6/6).

`scripts/JvmRecording.java` provides bounded local attach control for temporary
JFR recording in the JRE-only runtime. It accepts only start/dump/stop for a
fixed recording, omits initial environment/system/security properties and
limits recording duration/size. It is copied to `/tmp` only for diagnosis;
it adds no application endpoint or permanent recording flag. Its protocol is
the [OpenJDK local attach protocol](https://github.com/openjdk/jdk21u/blob/master/src/jdk.attach/linux/classes/sun/tools/attach/VirtualMachineImpl.java).

## Administrative forwarding ownership

The stalled administrative connection still belonged to an old `kubectl`
process created before the MySQL Pod rollout. `Ensure-DatabaseForward.ps1` now
records the Pod UID and forwarding PID and checks both before reusing a healthy
listener. Unknown owners are never stopped. Missing/mismatched ownership or
an explicit `-Refresh` recreates only the recognized project forwarder.
`results/mysql-forward-ownership-verification.json` confirms reuse for the same
Pod/PID and recreation after changing the recorded target UID. The old marked
fixture was then cleaned successfully; its recovery is separately recorded in
`results/interrupted-jfr-fixture-recovery.json`. The interrupted original run
remains incomplete, not retroactively converted to a passing benchmark.

## HTTP connection policy candidate

One order JFR survived the interruption. The recovered profile contains 332
Java execution samples in the early workload window, including connection
setup paths, with no single dominant method. Native waiting samples are kept
separate; this is not proof that HTTP setup explains every stall. The raw file,
export and bounded-window analysis are `results/order-recovered-cpu.jfr`,
`order-recovered-cpu-samples.json` and `order-recovered-cpu-analysis.json`.

The previous one-request Tomcat override is replaced by bounded reuse with
five-second client connection lifetimes, shorter than the existing Pod drain.
See [the exact connection policy](../docs/HTTP_CONNECTIONS.md). Apache pool
limits and retry rules remain unchanged. Acceptance requires live connection
reuse, functional checks, full/extended load and failover/drain checks; image
build or unit success alone does not close the latency investigation.

Build tooling also now checks native exit codes explicitly while preserving
stderr: Mockito warnings and Docker progress no longer abort redirected
PowerShell builds. Tests verify retained stdout/stderr, rejected nonzero exit,
restored error policy and executable paths with parent-directory segments.

The connection-reuse images passed 74 module tests (zero skips), live connection
reuse and 33 functional checks, but the isolated order load still failed:
`results/services-2026-11-27T06-54-27-815Z.json`, 29,471 requests, 68 HTTP
failures, 6,529 generator drops, p95 6352.13ms. Consistency and fixture cleanup
passed. This is retained as a failed capacity result; connection reuse alone
did not solve sustained latency. Host/runtime differences preclude attributing
all variance between these separate runs solely to that change.

## Fresh authentication read model

User-service now reads its JWT authentication snapshot with a single parameterized
JDBC join against its own `users` and `user_roles` tables, bypassing Hibernate
entity tracking for this frequent read. Each request still reads the database:
there is no account/status/role cache. Signature/expiry parsing and immutable
ID/email matching remain unchanged. Password login retains its repository path;
the JWT snapshot does not load password hashes or lazy relationships. It includes
every field used by the existing self-profile mapper.

Four additional database-backed tests cover self-profile fields/password exclusion,
immediate status/lock changes, current roles and replacement identity after email
reuse, and missing/injection-shaped email values. Existing JWT rejection/outage
tests now exercise the snapshot path. User's 22 tests passed with zero skips,
and live functional verification passed 33 checks with cleanup
(`results/functional-2026-11-27T07-08-45-571Z.json`). User image is
`ecommerce-user-service:http-auth-v1`; the other four remain `http-reuse-v1`.
The sustained and full load acceptance for this combination remains separate.

## Order history read model

Order's bounded history pages now use parameterized JDBC queries for headers,
items and (when necessary) the total count. The existing service read-only
transaction encloses these reads; ownership, exact money values and response
fields remain intact. Unsupported sort shapes retain the existing repository
path. There is no history cache and checkout writes are unchanged.

Order's 26 tests passed, including real-MySQL checkout concurrency checks. The
five modules now total 81 passing tests with no skips. Live functional checks
passed 33/33 with fixture cleanup (`results/functional-2026-11-27T07-25-40-721Z.json`).
The order image is `ecommerce-order-service:http-read-v1`.

The C1 order-only 300 RPS / 120-second run
`results/services-2026-11-27T07-26-09-865Z.json` completed 35,841 requests with
zero HTTP failures, but dropped 159 planned arrivals and had p95 3043.23ms.
Consistency and cleanup passed. This remains a failed capacity result.
A subsequent diagnostic also had slow intervals beyond startup; later fast
intervals must not replace the whole-run result.

## Measurement continuity

Windows and the Docker VM have different wall clocks after suspend/resume.
An apparent HPA delay calculated by subtracting their raw timestamps is invalid.
The benchmark wrapper now requires a fresh clock check before starting load.
Its explicit `-CalibrateClockOffset` option records a stable measured offset
without changing the shared VM clock or claiming the clocks are synchronized.
An uncertain calibration or a change exceeding two seconds at the final probe
invalidates the run. HTTP durations still use the host monotonic timer, and
the existing interruption guard remains enabled.

Ten-second arrival cohorts retain late completions in their scheduled cohort;
their request/error/drop totals reconcile with the whole run. Neither cohorts
nor clock calibration relax the zero-error, zero-drop, p95-under-1000ms criteria.

## Follow-up on November 30

The C2 trial with both thin SQL read models completed without a clock
interruption (`results/services-2026-11-30T07-56-51-863Z.json`). It sent 34,138
requests, had zero HTTP failures, dropped 1,862 planned arrivals and recorded
p95 4721.51ms. Consistency and fixture cleanup passed. Order and user scaled
from two to three ready Pods with no application restarts in the live snapshot;
all five VPA update modes remained Off. These observations do not make the
capacity result pass. C2 was rejected and both manifests were returned to C1,
matching Compose. The read-model and HTTP fixes remain deployed.

The module test totals and report names are saved in
`results/read-model-junit-verification.json`. Full-profile and graceful/fault
validation must be assessed separately from these unit and functional checks.

The attempted full run initially stopped before load because the VM offset
changed during calibration. Investigation found Ubuntu 24.04's active NTP
client competing with Hyper-V implicit synchronization. Stopping that client
let the node clock settle near Windows; it was then disabled following
Canonical's documented WSL policy. See [local clock correction and rollback](../docs/WSL_TIME_SYNC.md).
The full suite was restarted with the default strict alignment check, without
the diagnostic calibration exception. No application latency failure has been
retroactively attributed solely to the clock conflict.

The strict-clock full suite `results/services-2026-11-30T08-10-31-413Z.json`
then passed all 12 stages: 60,600 requests, zero HTTP failures and zero generator
drops, with every p95 below 1000ms (maximum stage p95 320.39ms). Consistency and
fixture cleanup passed. The [full table](SERVICE_RESULTS.md) was regenerated
from this exact file; its previous table is archived under
`results/SERVICE_RESULTS-before-read-model-20261130.md`.
Post-load smoke verification passed, including mapped CDS, backend connection
reuse, isolated databases, readiness and HPA-only policy. The latest functional
run passed 33/33 checks with cleanup
(`results/functional-2026-11-30T08-01-23-906Z.json`).

The extended order run `results/services-2026-11-30T08-19-47-948Z.json` also
passed: 300 RPS for 120 seconds, 36,000 requests, zero HTTP failures/drops,
p95 60.44ms, p99 875.22ms and maximum 1855.03ms. Consistency and cleanup passed.
This run deliberately included **graceful replacement of one user-service Pod**,
not just steady-state load. The monitor waited for three ready user Pods, then
requested ordinary deletion of one existing Pod at load second 30.82. Existing
preStop/grace settings remained active. Three ready replacement/survivor Pods
and removal of the old Pod were observed 16.88 seconds later. These are sampled
recovery observations, not a 16.88-second client outage; client error/drop counts
were zero throughout the run. Raw lifecycle evidence is
`results/user-drain-20261130.json`.

`verify-user-drain.mjs` is a companion monitor for a freshly started, separately
run order-history test. It never force-kills containers or changes scaling mode;
without a fresh matching load start and three ready user Pods it deletes none.
Load outcome and lifecycle outcome must both pass. The unchanged whole-run
latency threshold is p95 under one second, not a guarantee that every individual
request finishes within one second.

## Abrupt crash verification and generator correction

The first strict-clock abrupt-crash run
`results/failover-2026-11-30T08-22-23-769Z.json` had zero HTTP failures in both
scenarios. Product completed all 12,000 arrivals. Gateway completed 11,998 and
dropped two for scheduling lateness, so the overall run correctly failed.
Gateway's maximum observed in-flight count was 27 against capacity 1200;
concurrency exhaustion was not the drop reason. Its first five-second bucket
contained the deficit, before the crash at approximately second 20.46.

The harness started the arrival clock **before awaiting its initial Kubernetes
and timeline sample**, but installed its scheduling timer only afterward.
A preparation delay above 200ms therefore invented missed arrivals at time zero.
The initial sample now completes before the measured arrival clock starts,
matching the existing HTTP preflight. Monitoring during load remains inside
the measurement. Rate, duration, 200ms lateness limit, request deadline,
concurrency cap, crash action and zero-failure/drop acceptance are unchanged.
The report now records `loadStartedUtc`, marks preparation timeline samples
`measuring:false`, and retains bounded reason/time/in-flight samples for any
future drops. A same-parameter live rerun validates the corrected harness.

The failed run and its table remain archived
(`results/FAILOVER_RESULTS-startup-gap-20261130.md`); neither has been rewritten
as a pass. This correction is to the test harness, not an application capacity
increase or a change to retry behavior.

## Gateway crash connection recovery

The corrected-timer run `results/failover-2026-11-30T08-32-46-920Z.json`
eliminated the startup drops: 12,000 arrivals were sent in each scenario.
Product had zero HTTP failures, but gateway had **two actual 503 responses**
at crash seconds 20.57/20.58, so this distinct failure was not dismissed as
generator noise. The old table is retained as
`results/FAILOVER_RESULTS-gateway-connect-failure-20261130.md`.

The edge log `results/gateway-crash-edge-errors-20261130.log` shows `SC--`
connection failures, with no backend response and one retry already consumed.
Other reads recovered after the existing approximately one-second connection
retry delay. A reset during the crash can consume the single retry before a
subsequent connection reaches an available endpoint.

Public and direct-benchmark HAProxy now retain their base budget of one but
override the budget to **three for GET only**, using `http-request set-retries`.
The response-retry guard for non-GET, mutation behavior, timeouts, admission
limits and generator thresholds remain unchanged. This is bounded read recovery,
not suppression of failures or POST replay. See
[HAProxy's retry documentation](https://www.haproxy.com/documentation/haproxy-configuration-tutorials/reliability/retries/).
Both configurations passed validation with the actual HAProxy 3.2 image before
the running master was gracefully reloaded with USR2. Public product probing
and all 33 functional checks then passed, with fixture cleanup
(`results/functional-2026-11-30T10-05-19-328Z.json`).

The same-parameter crash rerun with the GET-specific edge policy passed
(`results/failover-2026-11-30T10-06-02-621Z.json`): **12,000 requests per
scenario, zero HTTP failures and zero generator drops**. Product p95 was
32.60ms and gateway p95 13.87ms. Container readiness after the abrupt kill was
observed within 24.15s and 9.72s respectively, sampled every five seconds.
Surviving replicas continued serving; these are recovery bounds, not client
outage durations. The [current failover table](FAILOVER_RESULTS.md) preserves
the scope and raw timeline link. The generator still performs no HTTP retries;
the documented production GET policies account for successful read recovery.

## Final validation with the deployed edge policy

The final complete suite `results/services-2026-11-30T10-11-39-897Z.json`
passed **12/12 stages, 60,600 requests, zero HTTP failures and zero generator
drops**. The largest stage p95 was order-history at 300 RPS, 367.59ms; login
p95 was 189.27ms and checkout 85.53ms. The maximum individual request was
1432.63ms. Stock/order consistency, all preparatory fault checks and fixture
cleanup passed. The final clock offset was 0.119s with 0.309s probe round trip.
The [full table](SERVICE_RESULTS.md) now references this exact run; the prior
November 30 table is retained as `results/SERVICE_RESULTS-before-edge-retry-20261130.md`.

Post-load smoke passed. Final inspection confirmed ten ready application Pods,
two per application; HPA min/max 2/3; all five VPAs Off; expected images and C1
flags; 512MiB application limits; and a ready MySQL with a 1GiB limit. The
Ubuntu NTP service remained inactive/disabled, with Hyper-V synchronization
retained. Deliberate process-crash restarts are recorded rather than hidden.

The benchmark utilities passed 11 Node checks, including the silent-network
JDBC deadline and stale-drain no-deletion regression. Native-process handling
passed four checks. The final index
`results/final-verification-20261130.json` links the 81 Java tests, 33 functional
checks, full suite, extended user drain, abrupt crash rerun, Compose input
validation and exact final runtime/source fingerprints.

These results establish the recorded local conditions. The read stages are
sequential deployment loads, not a per-Pod/concurrent-user limit, and crash
traffic is read-only. Node/database loss, crash-during-write, broader datasets,
longer soak tests and a resource-matched monolith comparison remain separate
experiments. The separate Compose stack was not started.
