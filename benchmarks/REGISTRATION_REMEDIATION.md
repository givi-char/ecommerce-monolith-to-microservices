# Registration timeout remediation — 2026-11-19

Follow-up: product filtering and inventory endpoint wiring have since been fixed.
Checkout now also has its own ten-second write-route budget; the other read routes
retain five seconds. See FUNCTIONAL_REMEDIATION.md for the complete replay.

## Cause and evidence

The functional test received **504 Gateway Timeout** from the API gateway on
`POST /api/v1/auth/register`. The performance profile applied a five-second
upstream response deadline to authentication as well as catalog reads. A timeout
does not imply rollback: user-service metrics recorded successful registrations,
and unknown-ID fixture accounts needed reconciliation after the client timed out.

First-use servlet initialization was visible in user-service logs. Node memory
pressure and swap were also observed (about 933 MiB swap in use and nonzero memory
PSI). These are observed contributors to cold response latency, not proof that
BCrypt alone caused the delay. No database privilege/validation error was found.

After deployment, a live first registration took **5503 ms** and returned **201**
through the new authentication route. This response exceeded the former five-second
budget. The next five registrations took **88–162 ms**. These are sequential
functional checks; they do not establish peak-load capacity or zero-error behavior.

## Changes

- user-service eagerly initializes its business DispatcherServlet.
- Its performance-profile ApplicationRunner exercises the registration existence
  query and BCrypt encode/verify path before readiness accepts traffic; it writes
  no fixture account. Password-encoder failure prevents successful startup.
- Gateway has a dedicated `/api/v1/auth/**` route with an **8000 ms** response
  budget. Other performance-profile routes retain their five-second budget.
  Client and edge deadlines remain bounded. POST is not automatically retried.
- Functional results save registration HTTP status and elapsed time, plus sanitized
  failure fields; passwords and tokens are not included.
- A registration-only mode verifies creation, login and duplicate rejection for
  six accounts. Fixture cleanup includes exact marked email reconciliation for a
  POST that may have committed after timeout. Earlier failed fixture runs are
  reconciled only by their exact timestamp-derived test email.
- Deployed images: `ecommerce-user-service:load-v9` and
  `ecommerce-api-gateway:load-v6`; Compose tags match Kubernetes.

## Verification

- user-service Maven verify: **15 tests, zero failures/errors**.
- api-gateway Maven verify: **7 tests, zero failures/errors**.
- New real-HTTP gateway regression: an upstream delays registration **5300 ms**;
  the gateway returns **201**, and the upstream receives exactly **one POST**.
- Earlier live registration check passed all 21 assertions and cleaned fixtures:
  [functional-2026-11-19T08-45-05-884Z.json](results/functional-2026-11-19T08-45-05-884Z.json).
- Final live registration run:
  [functional-2026-11-19T10-09-37-358Z.json](results/functional-2026-11-19T10-09-37-358Z.json).
- Final deployment smoke **passed** (ready replicas, HPA bounds, API contracts,
  Redis cache hits and monitoring targets):
  [deployment log](results/remediation-registration-gateway-deploy.log).

Repeat the focused check:

```powershell
powershell -NoProfile -File scripts/Finalize-Performance.ps1 -RegistrationOnly
```

Per-route response budgets use milliseconds, as documented in the
[Spring Cloud Gateway reference](https://docs.spring.io/spring-cloud-gateway/reference/spring-cloud-gateway-server-webflux/http-timeouts-configuration.html).

## Scope

This fixes the observed registration timeout and its test diagnostics. Memory
pressure remains a capacity concern; eight seconds is a bounded timeout, not a
latency target. The separate product filter/sort HTTP 400 and the broader
post-remediation checkout/load validation remain open. The complete thesis
application is not yet declared finished.
