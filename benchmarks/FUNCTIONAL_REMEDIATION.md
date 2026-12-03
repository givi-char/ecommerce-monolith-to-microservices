# Functional remediation results — 2026-11-19

## Verified outcome

**33/33 live functional/security assertions passed; fixture cleanup completed.**

Result: [functional-2026-11-19T11-25-50-509Z.json](results/functional-2026-11-19T11-25-50-509Z.json).
Console: [remediation-functional-deadlock-final.log](results/remediation-functional-deadlock-final.log).

The final run verified storefront delivery/CSP, registration/login, catalog access,
anonymous and ordinary-user write restrictions, removal of public internal-service
headers, administrator product creation, legacy search/sort aliases, automatic
inventory creation without SQL seeding, authorized stock changes, required checkout
keys, order creation, eight concurrent replays returning the same order, changed
payload rejection, exactly-once stock deduction, input/page bounds, deactivation
revoking an old JWT and email reuse not transferring the old account's identity.

## Defects fixed

| Defect | Evidence | Correction |
|---|---|---|
| Product filtering/sorting returned 400 or ignored legacy name | Running JAR had four controller arguments; edited source had five. JAR build preceded source edit. | Clean-build product load-v9; regression verifies name search and priceAmount -> price.amount. |
| Inventory never initialized for a new product | Provisioning returned 503; inventory's product client defaulted to its own localhost:8081. | Map PRODUCT_SERVICE_URL in application config, Kubernetes and Compose; require the resolved property. Deploy inventory load-v6. |
| Successful writes appeared as gateway timeouts | Registration 5503 ms and checkout 5605 ms exceeded the former five-second budget. | Dedicated auth eight-second and checkout POST ten-second response budgets; read routes remain five seconds. No automatic gateway POST retry. |
| Concurrent checkout replay returned 500 | Actual MySQL logs show CannotAcquireLockException / InnoDB deadlock on SELECT ... FOR UPDATE after INSERT IGNORE. H2 had passed. | No-op ON DUPLICATE KEY UPDATE takes an exclusive key lock immediately. Determine new insertion by generated saga identity, independent of JDBC affected-row mode. Deploy order load-v8. |
| Build/deployment could use stale source | Product source changed after Maven packaging. | clean verify plus input fingerprints checked after verification, after packaging and immediately before each built-service rollout. |
| Failed functional tests hid HTTP detail/unknown outcomes | Old reports only named an assertion; a timed-out POST may still commit. | Sanitized HTTP failure details, exact-email fixture reconciliation and a drain interval before deleting fixtures with unknown write outcomes. |

User-service performance startup also eagerly initializes its servlet and exercises
registration's query/password encoder before readiness. This reduces first-use
work; it does not eliminate resource contention after an idle process is paged out.

## Regression evidence

Latest module reports: product **15**, inventory **11**, user **15**, order **20**,
gateway **7** — **68 passing tests, zero failures/errors** across their latest
verified builds. Monolith: **73 tests, zero failures/errors, one skipped legacy E2E**.
[Machine-readable counts](results/remediation-test-counts.json).

Additional real-MySQL regression invokes the actual CheckoutCoordinator claim/replay
logic with a mocked order dispatch in a unique temporary database. Two JDBC modes
(useAffectedRows false/true), four rounds of sixteen concurrent replays each: **128
successful replays**, one initial dispatch per mode. Both tests passed and both
temporary databases were dropped. This isolated claim test supplements, rather than
replaces, the final real HTTP/order/stock test above. H2 alone did not reproduce the
InnoDB shared-to-exclusive lock upgrade deadlock.

[Order build/MySQL test/deployment log](results/remediation-checkout-deadlock-deploy.log).
[Inventory build/deployment log](results/remediation-inventory-wiring-deploy.log).
[Gateway delayed-response test/deployment log](results/remediation-checkout-gateway-deploy.log).
Deployment smoke reported ready replicas, expected HPA bounds, Redis cache hits,
service REST contracts and monitoring targets successfully.

MySQL integration tests are opt-in during plain Maven/CI runs. Local Finalize builds
of order-service run Verify-CheckoutMySql.ps1 automatically before image packaging;
credentials are kept in process environment and cleared afterward. The test only
creates/drops internally generated ecommerce_checkout_test_<uuid> schemas.

## Deployed images

- product-service: load-v9
- inventory-service: load-v6
- user-service: load-v9
- order-service: load-v8
- api-gateway: load-v7

Compose uses matching tags. HPA remains min 2 / max 3 for all five applications.

Repeat the live functional check:

```powershell
powershell -NoProfile -File scripts/Finalize-Performance.ps1 -FunctionalOnly
```

## Remaining limits

This is functional validation, not a new peak-load capacity result. During earlier
failed attempts, a successful checkout also took 10059 ms and exceeded even its new
ten-second deadline. Memory pressure/swap and approximately 620 MiB host free RAM
were observed; product/inventory REST calls were around 70–360 ms. These observations
do not isolate all local SQL/JVM latency. **Cold/contended latency is not declared
solved, and no zero-error peak-load guarantee is made.** No further timeout increase
was used to turn that failed run into a pass. The final run passed after the actual
MySQL replay defect was fixed.

Post-remediation peak-load measurements, backup restore verification, browser QA,
complete legacy payment/admin/seller parity and multi-node/database HA remain beyond
this completed functional follow-up. Single-node Minikube and one MySQL instance do
not provide machine-level failover. Existing historical failed load runs remain
failures and must not be relabeled successful based on these functional results.
