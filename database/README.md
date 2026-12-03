# Local MySQL migration and performance

Kubernetes applications use the internal `mysql:3306` Service. MySQL 8.0.46 runs
in one StatefulSet pod with a 2 GiB persistent claim, matching the original host
server version. Credentials come from `ecommerce-secrets`. It is a single
database instance, not a highly available database cluster.

The existing Windows database was copied, not deleted or overwritten. Every
one of its 16 tables passed an extended checksum comparison after import. The
temporary SQL dump is ignored by git and removed after the copy. MySQL data on
the PVC survives a pod restart; deleting the PVC would remove that copy.

For a new, empty destination:

```powershell
./scripts/Deploy-Performance.ps1 -CopyLegacyDatabase
```

Alternatively, after loading the MySQL image into Minikube and applying
`k8s/mysql.yaml`, run `scripts/Copy-LocalDatabase.ps1` and then deploy. Copying
requires the existing host MySQL on localhost:3306 and its local client tools.
The script refuses to import over a nonempty destination and checks table
checksums before application configuration is switched. Keep application writes
quiescent during the snapshot/cutover. Once applications write to the new
database, the original host copy is not automatically kept in sync.

`scripts/Ensure-DatabaseForward.ps1` supplies a loopback-only administrative
connection at localhost:13306. Load fixtures and schema updates use that port;
normal application traffic stays entirely on the cluster network. After a
cluster restart the forwarding helper can be run again. The original host
server remains on port 3306.

During diagnosis, normalized server statement timings were generally below a
millisecond while Java threads waited much longer for MySQL protocol replies
on the Docker-to-Windows path. Containerizing the copied database removes that
cross-host path. Its measured effect must be read from the repeated benchmark
reports; do not attribute a combined code/database change solely to splitting
the monolith into services. A monolith comparison must use the same database
location and resource budget.

The reference Docker Compose configuration continues to use the host database;
the Kubernetes benchmark configuration uses this migrated container database.
Do not compare those two network paths as though they were equivalent.
