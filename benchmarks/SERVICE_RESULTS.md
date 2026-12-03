# Independent service load verification

Source: `services-2026-11-30T12-55-54-242Z.json`. Start: 2026-11-30T12:55:54.242Z.

Fixture cleanup completed: True.

Each workload runs sequentially against its own Kubernetes Service and available replicas, through a temporary localhost HAProxy/NodePort route. Gateway tests use the application ingress. These are deployment results, not single-pod capacity guarantees. Login is password verification plus refresh-token storage; checkout includes current-price lookup, stock reduction and order persistence.

| Workload | Target RPS | Duration s | Requests | Failed | Generator drops | Successful RPS | p95 ms | p99 ms | 0 errors/drops and p95 < 1s |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---|
| product | 100 | 30 | 3000 | 0 | 0 | 99.98 | 8.93 | 15.39 | True |
| product | 300 | 30 | 9000 | 0 | 0 | 299.86 | 11.88 | 19.52 | True |
| inventory | 100 | 30 | 3000 | 0 | 0 | 100.00 | 8.40 | 15.53 | True |
| inventory | 300 | 30 | 9000 | 0 | 0 | 299.94 | 9.60 | 19.39 | True |
| user-profile | 100 | 30 | 3000 | 0 | 0 | 100.00 | 8.03 | 14.02 | True |
| user-profile | 300 | 30 | 9000 | 0 | 0 | 299.93 | 6.63 | 9.52 | True |
| order-history | 100 | 30 | 3000 | 0 | 0 | 99.49 | 15.27 | 306.99 | True |
| order-history | 300 | 30 | 9000 | 0 | 0 | 299.87 | 17.34 | 27.73 | True |
| gateway | 100 | 30 | 3000 | 0 | 0 | 100.00 | 10.48 | 14.31 | True |
| gateway | 300 | 30 | 9000 | 0 | 0 | 299.87 | 257.66 | 541.48 | True |
| login | 10 | 30 | 300 | 0 | 0 | 9.99 | 161.00 | 223.86 | True |
| checkout | 10 | 30 | 300 | 0 | 0 | 10.02 | 74.35 | 90.72 | True |

Stock/order consistency: {"stock":99699,"orders":301,"expectedStock":99699,"passed":true}.

Fault injection checks: {"lostResponseAfterRemoteCommit":true,"clientObservedLostResponse":true,"duplicateReserveExactlyOnce":true,"durableRecoveryRestoredStock":true,"cancelBeforeReserveBlocksLateMutation":true}.

Only marked, isolated fixture products/users are created. Inventory writes and orders use the fixture product; cleanup verifies markers and deletes only the matching records. The workload has a single stock row and one seeded order history. Broader datasets, long-duration soak tests and multi-node failures require separate verification. No claim of unlimited traffic, zero failures outside measured conditions, or superiority over a resource-matched monolith is established by this suite.
