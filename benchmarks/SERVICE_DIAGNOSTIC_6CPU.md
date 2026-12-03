# Independent service load verification

Source: `services-2026-11-17T11-19-43-349Z.json`. Start: 2026-11-17T11:19:43.349Z.

Diagnostic run: user-profile stages requested JVM thread dumps during timed measurements. These operations can perturb latency. Preserve these observations for diagnosis; use a separate run without diagnostics for final performance assessment.

Each workload runs sequentially against its own Kubernetes Service and available replicas, through a temporary localhost HAProxy/NodePort route. Gateway tests use the application ingress. These are deployment results, not single-pod capacity guarantees. Login is password verification plus refresh-token storage; checkout includes current-price lookup, stock reduction and order persistence.

| Workload | Target RPS | Duration s | Requests | Failed | Generator drops | Successful RPS | p95 ms | p99 ms | 0 failures and p95 < 1s |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---|
| product | 100 | 30 | 3000 | 0 | 0 | 99.99 | 327.67 | 1,241.42 | True |
| product | 300 | 30 | 9000 | 0 | 0 | 297.48 | 301.37 | 590.93 | True |
| inventory | 100 | 30 | 3000 | 0 | 0 | 99.99 | 34.56 | 396.26 | True |
| inventory | 300 | 30 | 9000 | 0 | 0 | 299.90 | 60.69 | 114.67 | True |
| user-profile | 100 | 30 | 3000 | 4 | 0 | 99.83 | 1,859.20 | 3,283.50 | False |
| user-profile | 300 | 30 | 9000 | 0 | 0 | 299.88 | 59.06 | 108.30 | True |
| order-history | 100 | 30 | 3000 | 0 | 0 | 99.96 | 457.22 | 937.07 | True |
| order-history | 300 | 30 | 8455 | 16 | 545 | 281.24 | 5,057.53 | 5,202.29 | False |
| gateway | 100 | 30 | 3000 | 0 | 0 | 99.98 | 1,482.92 | 5,134.94 | False |
| gateway | 300 | 30 | 5309 | 124 | 3691 | 147.90 | 8,641.48 | 10,005.29 | False |
| login | 10 | 30 | 300 | 300 | 0 | 0.00 | 10,014.02 | 10,015.04 | False |
| checkout | 10 | 30 | 300 | 299 | 0 | 0.03 | 10,014.07 | 10,015.24 | False |

Stock/order consistency: {"stock":99702,"orders":298,"expectedStock":99702,"passed":true}.

Fault injection checks: {"lostResponseAfterRemoteCommit":true,"clientObservedLostResponse":true,"duplicateReserveExactlyOnce":true,"durableRecoveryRestoredStock":true,"cancelBeforeReserveBlocksLateMutation":true}.

Only marked, isolated fixture products/users are created. Inventory writes and orders use the fixture product; cleanup verifies markers and deletes only the matching records. The workload has a single stock row and one seeded order history. Broader datasets, long-duration soak tests and multi-node failures require separate verification. No claim of unlimited traffic, zero failures outside measured conditions, or superiority over a resource-matched monolith is established by this suite.
