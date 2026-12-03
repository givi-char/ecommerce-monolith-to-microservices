# Service database cutover verification

Verified locally on 2026-11-25. Product, inventory, user and order use the four
databases documented in [database ownership](../docs/DATABASE_PER_SERVICE.md).
All four deployed images are `db-v1`; the gateway remains `load-v7` and has no SQL.

| Check | Observed result | Evidence under results/ |
|---|---|---|
| Synthetic real-MySQL migration | Ownership refusal, generated columns, identity counters, local FK preservation, account isolation and active-data overwrite protection passed | database-split-final-mysql-test.log; database-split-cutover.log |
| Pre-cutover backup | Original 18 tables and 4 routines restored and verified | database-split-cutover.log |
| Domain copy | 14 tables copied; row counts and checksums matched; 4 cross-service FKs omitted | database-split-cutover.log |
| Active ownership | All four ACTIVE; original domain archive unchanged | database-split-active-layout.log |
| Runtime account isolation | Own tables accessible, other service databases and archive denied | database-split-cutover.log |
| Functional HTTP/security/checkout | 33 checks passed, zero failures, fixture cleanup true | functional-2026-11-25T09-22-44-228Z.json |
| Independent service backups | All four restored and verified; local FKs self-contained | database-split-backup-verification.log |
| Compose database preparation | Four separate databases/accounts activated, reference data preserved | database-split-compose-initialization.log |
| Deployment smoke | Database names, users, secret references, HPA and HTTP checks passed | database-split-final-smoke.log |

Copied domain rows at cutover: product 15,040 (15,000 products and 40 taxonomy
rows), inventory 15,000, user 11, order 57. Administrative ownership/snapshot
tables are additional and have no runtime grants. All original tables remain
in the archive. Subsequent live writes belong to the service databases.

Latest microservice unit reports total 71 passing checks: product 15, inventory
11, user 18, order 20 and gateway 7. Four changed backend modules were rebuilt;
gateway code/image was unchanged. Order includes real-MySQL checkout replay
tests. Build output is in database-split-build.log and
database-split-build-remaining.log; the first build exposed an invalid trailing
line in user source, which was removed before the successful rebuild.

The migration self-test was added to the MySQL CI job; that remote CI run has
not been executed here. Compose configuration was validated without starting a
second application stack. This is database ownership and functional evidence;
it does not establish unlimited throughput, zero errors at peak load, physical
database high availability or superiority to the monolith. Earlier failing
load results remain recorded in [current performance status](CURRENT_STATUS.md).
