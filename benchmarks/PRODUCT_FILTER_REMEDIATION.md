# Product filter and sort remediation — 2026-11-19

## Cause

`GET /api/v1/products/filter?name=Functional%20test%20fixture&size=20&sort=priceAmount,asc`
returned HTTP 400. A request with `name` but default sorting returned an unfiltered
page. The deployed JAR predated the source change adding the legacy name and price
aliases: JAR built Nov 18 17:44:38 local; controller edited 17:45:01. Its compiled
method accepted four parameters, whereas current source accepted five. This was a
source/artifact mismatch, not a need to allow arbitrary database sort expressions.

## Remediation

- Clean-build, verify and deploy `ecommerce-product-service:load-v9`; Compose and
  Kubernetes use the same tag. New compiled controller has all five parameters.
- Add an HTTP controller regression for the exact legacy request. It verifies
  that the search text reaches ProductService and sorting targets `price.amount`.
- Finalize-Performance now runs `clean verify`, records hashes of source, resources,
  tests, POM and runtime Dockerfile, and refuses deployment if built-service inputs
  change during verification/packaging or before rollout.
- Functional failures now record the HTTP method, route, status and sanitized
  error fields. Tokens, passwords and successful authentication bodies are omitted.

## Validation

Product-service: 15 tests, zero failures/errors. load-v9 is deployed and the live
legacy filter/search/sort assertion passed. Full replay then found inventory's
missing product endpoint configuration and a separate checkout timeout; see
FUNCTIONAL_REMEDIATION.md for those fixes and final replay.
Build/deployment log: results/remediation-product-filter-deploy.log.

Expected invalid-input HTTP 400, anonymous HTTP 401 and unauthorized HTTP 403
responses are regression assertions, not failed application requests.
