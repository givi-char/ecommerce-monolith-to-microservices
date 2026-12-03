# Database ownership

Each business service has an independent MySQL database and runtime account.
The API gateway has no database. The local deployment uses one MySQL server and
one existing persistent volume; database isolation does not provide server or
disk fault tolerance.

| Service | Kubernetes database | Runtime account | Owned domain tables |
|---|---|---|---|
| product | ecommerce_product | ecommerce_product_svc | products, categories, brands, product_inventory_outbox |
| inventory | ecommerce_inventory | ecommerce_inventory_svc | inventory, inventory_operations |
| user | ecommerce_user | ecommerce_user_svc | users, user_roles, addresses, refresh_tokens |
| order | ecommerce_order | ecommerce_order_svc | orders, order_items, order_stock_operations, checkout_requests |

Ownership is declared in `database/service-databases.properties`. Each account
has table privileges only in its own database; product taxonomy is read-only.
Accounts cannot read another service's database or the original archive.
Database creation, schema updates and diagnostic fixtures use separate root
administration tooling. Applications do not run as root or generate schema at startup.

Four foreign keys crossing service boundaries were omitted from the new copies:
inventory/product, order-item/product, order/user and product/user. Local foreign
keys, indexes, generated columns and identity counters are retained. Services
resolve remote data through REST and use the existing outbox, stock operation
journal and checkout saga for recovery; there is no distributed SQL transaction
across runtime services.

## Migration and recovery

The controlled cutover stops gateway and backend traffic, creates a private
backup and verifies a temporary restore, copies fourteen domain tables, checks
row counts/checksums, provisions credentials, starts backends, activates the new
layout and reopens the gateway. HPA settings are restored afterward. This is a
planned maintenance operation, not a zero-downtime migration.

The original `ecommerce` database is retained as a pre-cutover archive. Its
legacy carts, cart_items, payments and seller_applications tables are not owned
by the extracted services. The archive is no longer a current replica of their
data. Before activation the migration can restore the old deployment settings;
after activation recovery must preserve the new databases and move forward.
ACTIVE ownership markers prevent rerunning preparation from overwriting live data.
Keep the private migration recovery files with the database backups.

```powershell
# Preview a cutover on an existing configured cluster.
powershell -NoProfile -File scripts/Migrate-ServiceDatabases.ps1 -WhatIf
# Execute a controlled cutover; an already-active layout is verified without copying.
powershell -NoProfile -File scripts/Migrate-ServiceDatabases.ps1
# Verify account isolation and inspect ownership without printing secrets.
powershell -NoProfile -File scripts/Invoke-ServiceDatabaseAdmin.ps1 -Operation verify
powershell -NoProfile -File scripts/Invoke-ServiceDatabaseAdmin.ps1 -Operation report
# Back up and restore-verify all four active service databases.
powershell -NoProfile -File scripts/Backup-LocalDatabase.ps1
```

Backups, recovery manifests and generated credentials stay in ignored,
owner-restricted `database/backups`. Automatic backup selects the active layout;
each service backup is restored and checked independently. Four sequential
backups under writes are not a single cross-service point-in-time snapshot;
quiesce writes for a coordinated application restore. No off-machine backup or
MySQL replication is configured by this change.

## Docker Compose

Compose uses the separate Windows MySQL server on port 3306 and database names
`ecommerce_compose_product`, `ecommerce_compose_inventory`,
`ecommerce_compose_user`, `ecommerce_compose_order`, with matching `_svc`
accounts. It never writes the reference monolith's `ecommerce` database.

With the root Compose application stack stopped, run
`scripts/Initialize-ComposeDatabase.ps1`. It verifies the owned bootstrap copy,
backs it up, migrates the four databases and writes generated credentials to
the ignored `.env`. Repeat runs retain active data and credentials. Validate
using `docker compose config --quiet`. Do not run Compose applications alongside
Minikube during performance measurements.

See [measured verification](../benchmarks/DATABASE_SPLIT_VERIFICATION.md).
