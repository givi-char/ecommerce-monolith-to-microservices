# Remediation progress — 2026-11-19

All five updated microservice images are deployed. The original remediation plan
has been implemented in source; runtime validation is still in progress.

Verified before the registration follow-up:
- 61 microservice tests passed; monolith 73 tests, 0 failures/errors, 1 skipped.
- Least-privilege MySQL accounts verified; isolated Compose database bootstrap passed.
- Deployment smoke passed on Nov 18. Two ready replicas per application verified Nov 19.

Registration follow-up:
- A failed POST returned HTTP 504 at the gateway's five-second upstream deadline.
- User-service eventually recorded successful registrations; a timed-out POST may
  therefore have committed. The old test did not save the status or reconcile an
  unknown-ID fixture. Those diagnostics and exact-email cleanup are now implemented.
- First-use servlet initialization and host/node memory pressure were observed.
- User-service now eagerly initializes its servlet and exercises registration's
  query and password encoder before ApplicationRunner completes/readiness opens.
- user-service load-v9 deployed; all 15 user-service tests pass.
- A live six-account registration/login/duplicate-rejection run passed, including
  cleanup: functional-2026-11-19T08-45-05-884Z.json. First registration 4649 ms;
  subsequent registrations 91–161 ms. This is functional validation, not a load test.
- Gateway authentication has an eight-second route budget; other upstream routes
  retain their performance-profile five-second budget. POST is not retried.
- All seven gateway tests pass, including a real HTTP upstream delayed 5300 ms
  which returns 201 through the gateway exactly once. load-v6 is deployed and
  final deployment smoke passed; see remediation-registration-gateway-deploy.log.
- Final six-account registration/login/duplicate check passed all 21 assertions
  and cleaned its fixtures: functional-2026-11-19T10-09-37-358Z.json. First
  registration 5503 ms (201, exceeding the former deadline); next five 88–162 ms.
  Earlier unknown-ID registration fixtures were reconciled successfully.
- Details and reproducible command: REGISTRATION_REMEDIATION.md.

Latest functional follow-up:
- Product filter/sort HTTP 400 fixed by rebuilding the stale product artifact as
  load-v9. All 15 product tests pass; live legacy name/price alias assertion passed.
  The build workflow now rejects source changes during packaging/before rollout.
- Full functional replay found inventory's product lookup defaulting to its own
  localhost. PRODUCT_SERVICE_URL and its property mapping are now wired in Kube
  and Compose; all 11 inventory tests pass, including real-bean HTTP wiring and
  missing-product rejection. Inventory load-v6 is deployed; live automatic stock
  provisioning without SQL seeding passed.
- Replay then found a successful 5605 ms checkout hidden by gateway's five-second
  deadline. POST /api/v1/orders now has a dedicated ten-second route budget;
  reads remain at five seconds. Gateway load-v7 is deployed.
  All seven gateway tests pass, including delayed registration AND checkout
  responses with exactly one upstream POST each. Latest microservice total: 68
  tests, zero failures/errors (each module's latest verified build).
- MySQL concurrent replay deadlock fixed: no-op exclusive-lock upsert replaces
  INSERT IGNORE followed by lock upgrade. New saga identity replaces affected-row
  counting. Order load-v8 deployed; real MySQL tests passed 128 concurrent replays
  across both JDBC affected-row modes in isolated temporary databases.
- Full checkout/security replay passed 33/33 assertions, with fixture cleanup:
  functional-2026-11-19T11-25-50-509Z.json. See FUNCTIONAL_REMEDIATION.md.
- Backup restore verification, browser QA and post-remediation peak-load
  measurements remain. Cold/contended latency is not declared solved; one earlier
  checkout took 10059 ms despite fast product/inventory REST calls. Do not report
  the whole project or peak zero-error objective complete.

Constraints: single-node Minikube (10 CPU, about 7 GiB), MySQL single instance;
node memory stalls/swap observed. Replicas do not provide machine/database HA.
No unlimited-capacity or zero-error peak-load guarantee has been established.
