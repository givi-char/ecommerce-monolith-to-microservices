# Local microservice operation

The root application is the original monolith/reference; the five `services/`
applications run independently. Do not forward business requests into the
monolith and count them as microservice requests.

## Existing local Minikube environment

Use the named `minikube` context. Database credentials and JWT/internal keys are
provided by `ecommerce-secrets`, never by committed real secrets. The workflow
applies additive schema changes and own-database restricted accounts; root is only
used for bootstrap and guarded diagnostics. Application images use
`imagePullPolicy: Never` and must be loaded into Minikube before deployment.

```powershell
# Test, build and load changed applications before rolling deployment.
powershell -NoProfile -File scripts/Finalize-Performance.ps1 -BuildChanged -BuildServicesCsv product-service,inventory-service,user-service,order-service,api-gateway -DeployOnly

# Core HTTP/security/order/stock verification and fixture cleanup.
powershell -NoProfile -File scripts/Finalize-Performance.ps1 -FunctionalOnly

# Original independent-service load thresholds; keep builds separate.
powershell -NoProfile -File scripts/Finalize-Performance.ps1 -ServiceSuiteOnly
```

This workflow updates an existing prepared cluster; it is not a fresh-machine
installer. A new environment also needs MySQL/PVC, Redis, the secrets, metrics
server, monitoring and the Docker `minikube` network. Do not run the root Compose
application stack concurrently with Minikube during a performance measurement.

## API contracts

- `POST /api/v1/auth/register` returns 201; passwords are 8..20 characters and
  require upper/lowercase, a digit and an allowed special character.
- Login returns access and refresh tokens. The current account/status/roles are
  checked server-side. Legacy refresh tokens without immutable user identity
  require signing in again.
- Catalog supports `/api/v1/products`, `/paged` and `/filter`; search uses `q` or
  the legacy `name`. `sort=priceAmount,asc` aliases `price.amount,asc`.
- Product writes require an administrator or the owning seller. Inventory writes
  require an administrator or the private service credential. Gateway requests
  have `X-Service-Key` stripped; it is not a public-client credential.
- Product creation durably queues inventory initialization. A new inventory row
  starts at zero; an administrator must add stock before checkout is possible.
- `POST /api/v1/orders` requires a bearer token and `Idempotency-Key` of 8..128
  characters. Keep the exact key and body when reconciling an unknown outcome.
  A committed replay returns the original order. PROCESSING means retry the
  same key later; KEY_REUSED/PRICE_CHANGED/FAILED require reviewing the result.
  Never generate a fresh key merely because the previous response timed out.
- Supplied item prices/currency are checked against fresh authoritative catalog
  data. Changed prices return 409 for explicit customer review.
- Paged APIs bound size to 1..100. Invalid bounds, null items and stock overflow
  are rejected; these expected 4xx responses are not capacity-test failures.

## Compose database isolation

`scripts/Initialize-ComposeDatabase.ps1` uses an owned `ecommerce_compose`
bootstrap copy, then migrates domain tables into four `ecommerce_compose_*`
databases with separate accounts. Stop the root Compose stack before running it.
Ownership, checksums and access isolation are verified before activation. Root
Compose requires the generated ignored `.env` credentials; the original monolith
database is not a write target. `docker compose config --quiet` validates the
configuration without starting another stack. Kubernetes uses four independent
`ecommerce_*` databases too. See [database ownership](DATABASE_PER_SERVICE.md)
for migration, archive retention and backup commands.

## Capacity and recovery

See [JVM runtime budgets](JVM_RUNTIME.md) for the measured code-cache GC issue
and the bounded runtime configuration checked by deployment smoke verification.

Use [scaling mode commands](SCALING_MODES.md) to select HPA-only, VPA-only or
combined operation. The normal deployment workflow retains that selection;
switch modes before starting a timed comparison.

Memory-only automatic VPA is installed alongside CPU-only HPA. See
[VPA policies and verified resize](../k8s/vpa/README.md). Run
`scripts/Finalize-Performance.ps1 -VerticalAutoscalingOnly` to install/reconcile
and verify it. VPA updates live Pod memory requests/limits; Deployment resource
values are the static fallback. Do not introduce CPU VPA or a memory HPA metric
into this ownership model.

All five applications use min 2 / max 4 HPA and active load sharing, not passive
standby. Readiness removes unhealthy endpoints; a Deployment replaces failed
Pods. CPU-driven scale-out needs metric collection, the HPA decision and startup;
it cannot protect every sudden burst by itself. One node/MySQL instance still
represents a machine/database failure boundary.

In the local HTTP/1.1 topology, HAProxy keeps client connections alive but closes
each backend connection after its response (`option http-server-close`). The four
Tomcat services allow up to 100 requests per connection with a five-second idle
timeout. Gateway and inter-service client pools retire connections within five
seconds, limiting endpoint pinning while allowing reuse. The existing ten-second
preStop delay and graceful shutdown let accepted requests finish. HAProxy allows
three retries for GET only; response retries for POST remain disabled. See
[the exact HTTP lifecycle policy](HTTP_CONNECTIONS.md) and [ingress settings](../edge/README.md).

For an extended public-route write check with isolated fixtures:

```powershell
powershell -NoProfile -File benchmarks/Run-ServiceSuite.ps1 -Workloads login,checkout -WriteSeconds 120 -WriteViaGateway
```

The original complete service test remains `benchmarks/Run-ServiceSuite.ps1`
with its default rates/durations. `-Diagnostics` adds SQL lock/host-pressure
observations and JVM thread dumps; use a separate run without it for final timing.

Use `-BackupOnly` to create a private database dump and verify an isolated restore.
The restore check creates and drops only its unique temporary database. Keep
benchmark JSON, HTTP failures and generator drops when reporting thesis results.
Functional tests alone do not establish peak capacity or zero-error behavior.
