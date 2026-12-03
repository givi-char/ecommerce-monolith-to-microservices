# Repository review — 2026-11-18

შემოწმების მთავარი შედეგი: ხუთივე სერვისი მუშაობს და მათი 40 ტესტი წარმატებულია,
მაგრამ უსაფრთხოების, პროდუქტის/მარაგის შექმნის, ვალიდაციისა და საიტის
ინტეგრაციის მნიშვნელოვანი ხარვეზები რჩება. ეს ანგარიში აღწერს ღია პრობლემებს;
ქვემოთ მოცემული დიაგნოსტიკური პროგრამები შესწორებები არ არის.

## Scope and verification

This is the historical Nov 18 audit. For subsequent source/runtime fixes and
33/33 live functional assertions, see [functional remediation](FUNCTIONAL_REMEDIATION.md)
and [current status](CURRENT_STATUS.md). Findings below describe the audited
version; they must not all be interpreted as still open in the deployed version.

Reviewed the legacy monolith, all five service applications, controllers,
authentication, order/stock transactions and journals, REST clients, caches,
Dockerfiles/Compose, Kubernetes deployments/Services/HPA/PDB, MySQL schema
scripts, monitoring and benchmark preparation/reporting. Application behavior
and deployment configuration were not changed during this review. New files
are this report and isolated diagnostic programs.

Fresh verification results:

| Component | Tests | Failures | Errors | Result |
|---|---:|---:|---:|---|
| Monolith, clean build | 73 | 0 | 1 | Build failed during integration-context initialization |
| product-service | 8 | 0 | 0 | Passed |
| inventory-service | 5 | 0 | 0 | Passed |
| user-service | 10 | 0 | 0 | Passed |
| order-service | 12 | 0 | 0 | Passed |
| api-gateway | 5 | 0 | 0 | Passed |

The first offline monolith attempt lacked cached compiler dependencies. After
downloading them, both normal and clean builds reached tests and failed on
unresolved `TEST_SHIPPING_EMAIL`. This is a reproducibility/configuration
failure, not evidence that all monolith business operations are broken. Its 72
other tests passed. The E2E method is marked disabled in source, yet context
initialization still failed in the observed run; no E2E success is claimed.

Current runtime smoke passed: all applications have two ready replicas, HPA
bounds are 2..3, all five disruption budgets match, product-to-inventory REST
works, Redis detail/page hits increased by 5/2, and application/kubelet scrape
targets were healthy. One Minikube node was observed, with actual quota ten CPU
cores and memory limit 7 GiB; MySQL has one bound 2 GiB PVC. No NetworkPolicies
were present in the default namespace.

Evidence: `results/repository-review-test-counts.json`, `repository-review-tests.json`,
`review-monolith-online.log`, `review-monolith-clean.log`, `review-<service>.log`,
`repository-review-runtime.log`, `repository-review-infrastructure.log` and
`repository-review-http.json`, all under `benchmarks/results/`.

## Confirmed findings, in priority order

### R01 — Critical: product and stock mutations have no authentication boundary

Gateway routes forward the entire `/api/v1/products/**` and
`/api/v1/inventory/**` trees. Product and inventory have no Spring Security
dependency/filter chain. Product POST/PUT/DELETE and stock PUT operations are
therefore unprotected. Seller ownership is also not enforced for product writes.
Compose publishes the individual service ports as well, so a gateway-only fix
would leave those paths exposed.

Harmless runtime probes sent empty invalid bodies: anonymous product POST and
inventory PUT reached validation and returned 400. This observation alone is
not proof of a successful anonymous write; the missing security boundary is
confirmed by the service code/configuration. No valid business mutations were
sent during this review.

Sources: `services/api-gateway/src/main/resources/application.yaml` routes;
product `controller/ProductController.java` and `pom.xml`; inventory
`controller/InventoryController.java` and `pom.xml`; `docker-compose.yml`.

Required: service-enforced authentication and authorization, seller ownership
checks, authenticated internal stock commands, and access restrictions on direct
service exposure. Verify anonymous/ordinary-user/seller/admin/service identities
at both gateway and direct service entry points.

### R02 — Critical: an old user JWT can authenticate a different account

User `security/jwt/JwtAuthenticationFilter.java:79` reads only the subject email;
line 96 loads the current account by that email without comparing the signed
`userId` claim. Email is editable through `UserServiceImpl.updateUser` and can
subsequently be registered to another account.

The real filter was executed with synthetic accounts: a signed token for ID 101
and a repository result for ID 202 with the same email authenticated principal
202 and reached the downstream chain. This confirms the identity-binding flaw
without touching a database. The same probe confirmed that a deleted-account
`UsernameNotFoundException` escapes the filter rather than becoming a deliberate
401. Backend lookup failures also need a deliberate unavailable response.

Evidence: [probe](review/JwtIdentityProbe.java), `results/review-jwt-identity.log`.
Required: bind authentication to the immutable account ID, reject subject/ID
mismatches, handle deleted accounts, and cover email reuse with regression tests.

### R03 — High: newly created products have no inventory provisioning path

Product `service/impl/ProductServiceImpl.createProduct` saves only the product.
Inventory exposes read/increase/reduce/cancel operations; increase requires an
existing inventory row. There is no initial-inventory create endpoint/event in
these services. Thus a product created through this microservice API cannot be
stocked through its normal API until another process creates its inventory row.
The monolith does initialize inventory, so functionality differs.

The benchmark hides this gap: `service-suite.mjs` calls the Java SQL fixture
`seed` immediately after creating its test product. Required: an idempotent,
recoverable inventory-provisioning workflow and a real create → stock → checkout
integration test that does not seed stock by direct SQL.

### R04 — High: checkout has no client-level idempotency

Order `OrderController.createOrder` accepts no checkout idempotency key and
`OrderServiceImpl.createOrder` generates a fresh saga UUID each call. Durable
inventory operation IDs prevent replay of one stock operation, but repeating
the original HTTP checkout creates a different saga and can create another
order/decrement. A lost response therefore leaves the client unable to safely
retry checkout. Current proxies correctly avoid automatic POST retry.

Required: a per-user checkout key, request-fingerprint conflict detection,
durable result/state and a lost-response/retry test across replicas.

### R05 — High: account revocation is inconsistent between services

User-service reloads current account state and roles. Order's
`security/JwtAuthenticationFilter.java` trusts signed claims without checking
current account status or role changes. A previously issued token can continue
authorizing order requests after user deactivation/deletion or role removal
until expiry. Configured access-token lifetime is fifteen minutes. This follows
the code path; a live deactivation experiment was not performed on real users.

Required: explicitly define revocation latency and enforce it consistently with
an appropriate account/token version, revocation mechanism or introspection
policy. Issuer/audience and distinct access/refresh-key constraints also need
explicit validation.

### R06 — High: the legacy website is not functionally migrated to these APIs

Legacy JavaScript requests `/api/v1/cart`, payment routes, `/checkout/place-order`
and GET `/api/v1/products?...`. Gateway has no cart/payment/UI routes; product
list is instead `/api/v1/products/paged`. Harmless runtime reads confirmed cart
404 and legacy product-list 405. Other differences include inventory paths,
filtering, seller/order management and response contracts.

Sources: `src/main/resources/static/js/cart.js`, `checkout.js`, `product-list.js`,
`product/list.js`, `product/details.js`, seller scripts and gateway routes.
Required: a route/DTO/authorization compatibility matrix and an actual browser
purchase journey. API load results are not website/user-journey validation.

### R07 — High: stock increase can wrap into a negative quantity

Inventory `service/impl/InventoryServiceImpl.java:54` adds two Java integers
without overflow detection. Executing the real method with an in-memory
repository returned `-2147483648` when increasing `2147483647` by one.
No database or live stock was changed by the probe.

Evidence: [probe](review/InventoryOverflowProbe.java),
`results/review-inventory-overflow.log`. Required: checked arithmetic, a defined
maximum stock value and a deliberate 4xx response with transaction rollback.

### R08 — High: order/user pagination and order items lack safe bounds

Order/user/admin controllers accept page/size directly, unlike the bounded
product controller. A real order-controller call accepted size 2147483647;
negative page threw an uncaught `IllegalArgumentException`. A request containing
`items: [null]` produced zero Bean Validation violations, then would reach the
journal's item dereference. The public unpaged order-history endpoint also has
no result bound.

Evidence: [probe](review/OrderInputProbe.java), `results/review-order-input.log`.
Required: consistent 0-based page validation, size 1..100, non-null validated
items, bounded/deprecated unpaged operations and deterministic sorting.
See [Spring MVC validation](https://docs.spring.io/spring-framework/reference/web/webmvc/mvc-controller/ann-validation.html).

### R09 — High: peak-load reliability remains unverified and previously failed

The latest full service-load run is still a failure: 58,421 attempts, 647 failed
requests, 2,179 generator drops; final stock/order consistency was unavailable.
Memory/I/O stalls, cache timeouts and SQL-pool exhaustion were recorded.
These are previous measurements, not a new stress test during this review.
See [read-path validation](READ_PATH_VALIDATION.md) for raw sources and limits.

HPA configuration itself matches the requested 2..3 bounds and CPU target 60%.
With request 250m, that target is 150m average CPU per Pod. CPU-only HPA does
not directly observe queue depth, response latency or SQL waits. It also cannot
remove JVM startup time or create node memory. All-five simultaneous peak
capacity remains unproven. See [Kubernetes HPA](https://kubernetes.io/docs/concepts/workloads/autoscaling/horizontal-pod-autoscale/).

### R10 — High for availability: shared infrastructure is a common failure point

All application replicas share one node; MySQL and Redis each have one instance.
The PVC protects MySQL persistence across Pod replacement but is not database
replication or a verified backup. PDB minAvailable=1 protects voluntary eviction,
not machine failure. Every business service uses the same `ecommerce` database
as root, so data ownership and privilege boundaries are not separated. Local
JDBC TLS is disabled as documented; these settings need an explicit production
deployment policy. No default-namespace NetworkPolicy isolation was observed.

Required: measured capacity headroom, failure domains, least-privilege accounts,
backup/restore validation and dependency availability planning. Validate CNI
policy enforcement before treating any network-policy manifests as protection.

## Other gaps and risks requiring targeted work

- **Refresh and login concurrency:** refresh validates the old token before the
  account lock used by replacement, without rechecking it under that lock.
  Concurrent replay/rotation needs an integration test; it was not reproduced
  in this audit. Refresh checks ACTIVE but not `lockedUntil`. Failed-login
  increments use read-modify-save and can lose concurrent increments. Eight
  simultaneous token-creation tests do not cover these cases.
- **Monolith optimistic retries:** stock retry loops execute inside the same
  service transaction. A failed repository operation can mark that transaction
  rollback-only, and flush/commit can raise a conflict outside the loop. These
  loops do not establish reliable transaction-level retries. Validate against
  MySQL and retry the entire operation in a fresh transaction when appropriate.
  [Spring transaction propagation](https://docs.spring.io/spring-framework/reference/data-access/transaction/declarative/tx-propagation.html).
- **Pagination/benchmark representativeness:** product accepts no REST sort
  argument, although benchmark URLs supply one; `PageRequest.of(page,size)` is
  unsorted. In the benchmark's list branch `i % 5` is always zero, so it repeatedly
  loads page zero. Order-history starts with one seeded order and stock traffic
  shares one fixture row. These experiments do not cover diverse large histories,
  multi-product contention, full browser use or equal-budget monolith parity.
- **Schema lifecycle:** services use `ddl-auto: none`; Java entity annotations
  do not create missing schema/indexes. Deployment relies on the existing/copied
  legacy schema and manual additive SQL. Introduce versioned ownership/migration
  and empty-database deployment tests. Do not delete the reference monolith DB.
- **Docker/operations:** Compose has no application CPU/RAM limits or readiness
  healthchecks and uses start-order dependency checks. It publishes every
  application port; it is not equivalent to the bounded Kubernetes experiment.
  Fixed container names/host ports also prevent ordinary Compose scaling.
  MySQL is external to this Compose file, unlike Kubernetes' cloned instance.
- **Retention and monitoring:** operation journals have no retention/archive
  policy; indiscriminate deletion would break late-retry idempotency. MySQL's
  2 GiB PVC needs growth monitoring. Prometheus/Grafana use ephemeral storage;
  historical dashboards/metrics are not durable experiment archives.
- **Build/test automation:** root Maven verify builds the monolith only, not
  the five independent projects. No repository CI workflow was found, and
  `.github` is ignored. Add explicit all-module verification and MySQL-backed
  security/transaction/contract tests without replacing them with benchmark
  success flags.
- **Clock:** the last separate read-only VM audit measured approximately 22s
  offset from Windows and failed its two-second bound. It has not been proven
  that this offset caused the anomalous CPU sample; final comparative benchmark
  runs need a stable clock/telemetry environment.

## What is already implemented

Five separately built applications, gateway REST routing, Kubernetes Services,
2..3 CPU HPA on every application, probes, graceful shutdown, zero-unavailable
rolling updates and disruption budgets are present. Product has shared Redis
detail/page caches and fresh checkout lookup. REST clients have bounded pools
and timeouts. Keyed stock operations and durable compensation journals address
ambiguous stock-operation responses. JWT signature verification and core
user/order ownership checks exist. MySQL PVC, Prometheus/Grafana and repeatable
service/spike/failover harnesses are present. These are useful implemented
building blocks; the findings above limit their completeness.

## Fix order and acceptance checks

1. Close R01/R02 first: authentication at every entry point, immutable JWT
   identity binding, seller ownership and internal stock authorization.
2. Fix product/inventory provisioning and checkout idempotency; verify create →
   stock → buy and lost-response retries through real HTTP and MySQL.
3. Fix arithmetic/input bounds, revocation/refresh behavior and legacy API/UI
   compatibility with focused regression and contract tests.
4. Make clean builds/E2E self-contained, then run the same all-service suite on
   a stable environment with capacity headroom and reliable telemetry.
5. Require zero HTTP failures, zero dropped arrivals, correct stock/order totals
   and the original latency thresholds. Then repeat sudden-load, failover and
   resource-matched monolith comparisons with equivalent functionality/cache
   policy. Do not infer superiority from additional hardware or simpler routes.

## Reproducing the isolated diagnostics

After Maven verify has generated the service test classpaths:

```powershell
./benchmarks/review/Run-Probes.ps1
```

These programs use synthetic accounts, repository stubs and DTO validation;
they do not connect to a database or mutate a running application. Original
review-* logs reproduce the audited defects. Run-Probes.ps1 has since been
updated to assert corrected identity, overflow and input-rejection behavior;
its current zero exit status indicates those targeted assertions passed, with
new verified-* logs. It does not certify every finding in this historical audit.

This review did not include a dependency-CVE scanner, a complete browser E2E,
multi-node failure, all-fifteen-Pod concurrent peak or an equal-resource monolith
comparison. It is not a proof that no additional defects exist.
