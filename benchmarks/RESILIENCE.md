# Load and stock recovery changes

The initial independent-service suite reproduced SQL pool starvation, long
authentication/order response times, upstream timeouts, and a stock discrepancy:
282 units were removed for 263 persisted fixture orders. Failed HTTP responses
were therefore not a reliable indication that the remote mutation did not run.
See `SERVICE_FAILURES_BEFORE_FIX.md`; original JSON is retained in `results/`.

## Correctness before throughput

- Order stock mutations carry a persistent UUID idempotency key. Inventory locks
  its operation record and stock row in one local transaction. Repeating the
  same operation/input cannot remove stock twice; different input returns 409.
- Cancelling a reservation restores it once. Cancellation before a delayed
  reservation creates a tombstone, so the late request cannot remove stock.
- Before sending REST calls, order-service commits an operation journal. Failed
  or ambiguous calls cancel every prepared operation, including an operation
  whose response was lost. Failed compensation remains `CANCEL_PENDING` and is
  retried every five seconds, across process/pod restarts.
- Order persistence and marking its operations `COMPLETED` share one SQL
  transaction. Recovery does not cancel committed orders. Pending operations
  left by a crashed process become eligible after 15 minutes; order size is
  bounded at 50 items. Recovery is eventual while inventory/SQL is unavailable.
- Product/inventory REST calls run outside the order SQL transaction, avoiding
  occupied JDBC connections while waiting on the network.

Apply the additive schema with `scripts/Apply-LoadSchema.ps1` before deploying
the new order/inventory images. `Deploy-Performance.ps1` includes this step.
The two tables belong to the respective services even though this local project
currently uses one MySQL schema. Existing, unkeyed inventory update endpoints
remain compatible; their arbitrary client retries do not become idempotent.
Order POST itself is not a client idempotency contract: repeatedly submitting a
new order can create another order. Operation journals must be retained while
their keys could be replayed.

## Measured resource changes

The repeated suite additionally reproduced whole-node memory pressure: the
control-plane API timed out and Linux memory PSI showed roughly half the time
in full memory stalls during the affected window. JVM limits now use explicit
128 MiB heaps, G1, bounded native areas and smaller pod requests/limits rather
than multiplying percentage-sized heaps across fifteen pods. Subsequent results
must include both latency and memory pressure; an absence of OOM kills alone
does not demonstrate adequate memory headroom.

A subsequent six-core spike recorded throttling in 98.57% of sampled CPU quota
accounting periods, despite a maximum sampled node memory of 5.43 GiB. The
ten-core verification profile therefore changes CPU capacity without increasing
RAM or replica bounds. See [six-core observations](SPIKE_6CPU_15S_METRICS.md).
CPU and memory pressure have distinct scopes and must both be measured; neither
a healthy heap nor a running control plane proves adequate CPU headroom.

Kubernetes product/user/inventory/order use 16/12/8/8 maximum JDBC connections
per pod, with warm pools and 32 servlet workers. The current HPA maxima (three
pods for each business service) allow 132 application
connections against the measured MySQL limit of 151;
other applications and administrative connections consume the remaining budget.
Kubernetes JDBC URLs use the internal MySQL Service with `useLocalSessionState`
and prepared statement caching. See [the database migration](../database/README.md)
for the checksum-verified copy from the original Windows database. TLS is
disabled on this local cluster path; an external deployment needs its own
verified TLS/database configuration. The reference Compose path still uses
the original host database and must be reported separately.

Authenticated user ownership checks reuse the already verified account principal
and avoid another SQL lookup. Self-profile responses also reuse that request's
freshly SQL-loaded principal, removing a second account query. Other-account
reads still query the repository; no account snapshot is cached across requests.
User/role fetch queries avoid secondary role reads.
Account roles are still loaded from the database during JWT authentication.
User/role reads use reusable explicit fetch queries; SQL/query-plan regression
tests verify one statement per account lookup. User/order JWT filters verify
the signature once per request using shared immutable parsers. Read-only query
and cryptographic initialization run before the performance-profile readiness
transition, reducing the first-request work on newly added pods.
Product/inventory also execute bounded, read-only local HTTP warmup before
readiness so servlet initialization, mapping and response serialization finish
before a new pod receives public traffic.
Product cache hits avoid starting transactions. Catalog browsing is cached for
30 seconds; order price/status lookup explicitly bypasses that cache.

HAProxy (`edge/compose.yaml`, localhost:18090) uses the Kubernetes NodePort and
avoids the Windows SSH tunnel. It admits at most 128 simultaneous backend
requests and bounds the queue/timeouts. HPA adds pods after metrics detect load;
it cannot instantly provision a warmed JVM. No limits were removed, and no
unlimited-load or unconditional zero-failure guarantee is made.

Every application now retains two active pods and can scale up to three, as
requested after the earlier performance runs. This permits ten to fifteen
application pods and needs measured memory headroom; the earlier results used
different replica floors and do not validate simultaneous peak load on fifteen
JVMs. Shutdown waits ten seconds for endpoint
propagation before graceful draining. HAProxy retains a base retry budget of
one and overrides it to three for GET on connection failure, an empty response
or 503; ambiguous-response retries are disabled unless the method is GET.
Gateway retries GET once on 502/503/504 only.
Order POST is not replayed after an ambiguous response. End-to-end benchmark
failure counts include these explicit production retry policies; the generator
does not retry, and zero client failures would not imply zero backend retries.

The crash test reproduced an exhausted upstream connection refusal rendered
as gateway HTTP 500. A narrow gateway error handler now renders ConnectException
(including wrapped causes) as 503 before the response is committed, allowing
the existing GET-only edge retry. Application exceptions/HTTP 500 and already
committed responses are unchanged. This does not make ambiguous POST retries safe.

## Repeatable verification

Product page reads now use a shared five-second Redis cache for the first five
pages, up to 100 items per page. Service-managed product writes invalidate these
pages after commit. Regression tests verify cache hits avoid SQL transactions,
serialization preserves page content, and writes invalidate cached results.
Inventory reads and paged order history use explicit JPQL so repeated reads
reuse Hibernate query plans; both retain fresh database state. Runtime smoke
verification checks actual Redis hits for both product details and page lists.
These application optimizations must be reported separately from architecture
effects when comparing with the monolith, or applied equivalently to both.

```powershell
./benchmarks/Run-ServiceSuite.ps1
./benchmarks/Analyze-ServiceSuite.ps1
```

The suite sequentially runs direct product, inventory, authenticated user,
populated order-history and gateway reads at 100 and 300 RPS for 30 seconds each;
login and real checkout run separately at 10 RPS for 30 seconds. It deliberately
loses a response after inventory committed, repeats the same operation 20 times,
verifies durable journal recovery, and verifies cancellation before a late
reserve. These checks use only marked fixture users/products, then clean them
and the temporary direct-service routes. Secrets and JWTs are not written into
result JSON. Failed requests and generator drops count as failures; p95 must
remain below one second. Fixtures use one inventory row and one seeded order
history and do not establish capacity for all possible data distributions.

The native sudden-user benchmark additionally requires **zero failures** in
every phase; historical runs retain their original threshold interpretation.
It retains up to one idle keep-alive connection per peak user, rather than
artificially forcing most users to reconnect during their one-second think time.
Compare the monolith only with the same resource, network, generator and data
budgets. This work has not yet established a resource-matched monolith result.
