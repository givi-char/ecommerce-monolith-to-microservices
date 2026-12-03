# Independent service load verification

Source: `services-2026-11-17T07-10-18-984Z.json`. Start: 2026-11-17T07-10-18-984Z.

Each workload runs sequentially against its own Kubernetes Service and available replicas, through a temporary localhost HAProxy/NodePort route. Gateway tests use the application ingress. These are deployment results, not single-pod capacity guarantees. Login is password verification plus refresh-token storage; checkout includes current-price lookup, stock reduction and order persistence.

| Workload | Target RPS | Duration s | Requests | Failed | Generator drops | Successful RPS | p95 ms | p99 ms | 0 failures and p95 < 1s |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---|
| product | 100 | 30 | 3000 | 125 | 0 | 85.18 | 9,637.90 | 10,011.29 | False |
| product | 300 | 30 | 8951 | 0 | 49 | 247.78 | 4,965.87 | 6,397.67 | False |
| inventory | 100 | 30 | 3000 | 0 | 0 | 99.98 | 31.55 | 62.34 | True |
| inventory | 300 | 30 | 9000 | 0 | 0 | 290.54 | 1,223.48 | 1,442.80 | False |
| user-profile | 100 | 30 | 3000 | 0 | 0 | 96.77 | 4,222.20 | 6,449.42 | False |
| user-profile | 300 | 30 | 5586 | 1 | 3414 | 147.93 | 8,356.29 | 8,499.42 | False |
| order-history | 100 | 30 | 3000 | 0 | 0 | 99.96 | 7,286.77 | 7,676.81 | False |
| order-history | 300 | 30 | 9000 | 0 | 0 | 298.81 | 193.27 | 288.00 | True |
| gateway | 100 | 30 | 3000 | 195 | 0 | 83.33 | 10,001.10 | 10,009.88 | False |
| gateway | 300 | 30 | 6278 | 0 | 2722 | 181.97 | 7,215.58 | 7,907.07 | False |
| login | 10 | 30 | 300 | 0 | 0 | 9.97 | 446.39 | 3,792.82 | True |
| checkout | 10 | 30 | 300 | 0 | 0 | 10.01 | 5,282.36 | 7,721.86 | False |

Stock/order consistency: {"stock":99699,"orders":301,"expectedStock":99699,"passed":true}.

Fault injection checks: {"lostResponseAfterRemoteCommit":true,"clientObservedLostResponse":true,"duplicateReserveExactlyOnce":true,"durableRecoveryRestoredStock":true,"cancelBeforeReserveBlocksLateMutation":true}.

Only marked, isolated fixture products/users are created. Inventory writes and orders use the fixture product; cleanup verifies markers and deletes only the matching records. The workload has a single stock row and one seeded order history. Broader datasets, long-duration soak tests and multi-node failures require separate verification. No claim of unlimited traffic, zero failures outside measured conditions, or superiority over a resource-matched monolith is established by this suite.
