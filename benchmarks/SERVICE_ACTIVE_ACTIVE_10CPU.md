# Independent service load verification

Source: `services-2026-11-17T11-37-26-933Z.json`. Start: 2026-11-17T11:37:26.933Z.

Each workload runs sequentially against its own Kubernetes Service and available replicas, through a temporary localhost HAProxy/NodePort route. Gateway tests use the application ingress. These are deployment results, not single-pod capacity guarantees. Login is password verification plus refresh-token storage; checkout includes current-price lookup, stock reduction and order persistence.

| Workload | Target RPS | Duration s | Requests | Failed | Generator drops | Successful RPS | p95 ms | p99 ms | 0 failures and p95 < 1s |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---|
| product | 100 | 30 | 3000 | 0 | 0 | 100.00 | 15.31 | 32.89 | True |
| product | 300 | 30 | 9000 | 0 | 0 | 299.87 | 18.91 | 32.45 | True |
| inventory | 100 | 30 | 3000 | 0 | 0 | 100.01 | 469.74 | 1,472.29 | True |
| inventory | 300 | 30 | 9000 | 0 | 0 | 299.86 | 20.15 | 61.30 | True |
| user-profile | 100 | 30 | 3000 | 0 | 0 | 100.00 | 1,143.55 | 1,662.93 | False |
| user-profile | 300 | 30 | 9000 | 0 | 0 | 299.93 | 78.70 | 130.79 | True |
| order-history | 100 | 30 | 3000 | 0 | 0 | 100.00 | 1,414.83 | 1,993.53 | False |
| order-history | 300 | 30 | 9000 | 0 | 0 | 299.63 | 297.28 | 428.03 | True |
| gateway | 100 | 30 | 3000 | 0 | 0 | 99.99 | 200.97 | 1,762.19 | True |
| gateway | 300 | 30 | 9000 | 0 | 0 | 299.13 | 47.17 | 108.34 | True |
| login | 10 | 30 | 300 | 0 | 0 | 9.95 | 2,622.91 | 3,159.15 | False |
| checkout | 10 | 30 | 300 | 0 | 0 | 10.02 | 1,408.61 | 2,315.39 | False |

Stock/order consistency: {"stock":99699,"orders":301,"expectedStock":99699,"passed":true}.

Fault injection checks: {"lostResponseAfterRemoteCommit":true,"clientObservedLostResponse":true,"duplicateReserveExactlyOnce":true,"durableRecoveryRestoredStock":true,"cancelBeforeReserveBlocksLateMutation":true}.

Only marked, isolated fixture products/users are created. Inventory writes and orders use the fixture product; cleanup verifies markers and deletes only the matching records. The workload has a single stock row and one seeded order history. Broader datasets, long-duration soak tests and multi-node failures require separate verification. No claim of unlimited traffic, zero failures outside measured conditions, or superiority over a resource-matched monolith is established by this suite.
