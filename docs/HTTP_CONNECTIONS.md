# Bounded internal HTTP connection reuse

The performance profile allows up to 100 requests per Tomcat connection and
closes an idle connection after five seconds. The previous Kubernetes/Compose
override of one request disabled reuse entirely. This setting avoids repeatedly
creating TCP connections for normal service-to-service REST traffic. See the
[Spring Boot properties](https://docs.spring.io/spring-boot/4.1/appendix/application-properties/index.html).

Apache HTTP clients in product, inventory and order keep connections for at
most five seconds, validate after one second of inactivity and evict idle
connections after two seconds. Gateway's Reactor pool uses a five-second
maximum lifetime and two-second idle timeout. The existing ten-second preStop
delay, graceful shutdown and 45-second Pod grace period remain in place.
The short connection lifetime limits endpoint pinning during HPA scale-down;
it does not make a shared-node or database outage harmless. See
[Apache connection management](https://hc.apache.org/httpcomponents-client-5.6.x/connection-management.html).

Pool capacities, SQL limits, client acquisition/read deadlines, public HAProxy
queue limits and failure criteria are unchanged. Apache automatic retries remain
disabled. Existing explicit reservation retries still require the same durable
idempotency key; ordinary inventory mutations and checkout POSTs gain no retry.
Public and benchmark HAProxy continue to close backend connections per request.
Their base retry budget is one, with a method-scoped override of three for GET.
The non-GET response-retry guard is unchanged. This separately addresses the
brief NodePort endpoint-removal race after an abrupt gateway process crash;
it does not add mutation replay or change Apache client retry behavior.

The order HTTP integration test checks reuse for GET and POST, then continues
making requests below the idle-eviction interval and verifies that the original
connection is retired after its maximum age. Existing tests retain the bounded
wait, mutation retry and current-price contracts. Live smoke verification uses
two requests to each backend Pod with one curl process: the first must create
one connection, the second must create none. Deployment load/drain/failover
results are recorded in the [latency remediation report](../benchmarks/LATENCY_REMEDIATION_2026_11_27.md);
passing the unit check alone does not establish load or failover capacity.
