# Independent service load verification

Source: `services-2026-11-16T12-45-51-994Z.json`. Start: 2026-11-16T12-45-51-994Z.

Each workload runs sequentially against its own Kubernetes Service and available replicas, through a temporary localhost HAProxy/NodePort route. Gateway tests use the application ingress. These are deployment results, not single-pod capacity guarantees. Login is password verification plus refresh-token storage; checkout includes current-price lookup, stock reduction and order persistence.

| Workload | Target RPS | Duration s | Requests | Failed | Generator drops | Successful RPS | p95 ms | p99 ms | 0 failures and p95 < 1s |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---|
| product | 100 | 30 | 3000 | 0 | 0 | 99.94 | 35.91 | 144.26 | True |
| product | 300 | 30 | 9000 | 0 | 0 | 299.83 | 29.33 | 56.39 | True |
| inventory | 100 | 30 | 3000 | 0 | 0 | 99.99 | 30.74 | 70.59 | True |
| inventory | 300 | 30 | 9000 | 0 | 0 | 298.39 | 291.81 | 537.54 | True |
| user-profile | 100 | 30 | 3000 | 1578 | 0 | 35.54 | 10,010.92 | 10,014.02 | False |
| user-profile | 300 | 30 | 3900 | 1633 | 5100 | 57.16 | 10,010.90 | 10,013.63 | False |
| order-history | 100 | 30 | 3000 | 363 | 0 | 78.25 | 8,627.69 | 9,088.16 | False |
| order-history | 300 | 30 | 5640 | 111 | 3360 | 157.19 | 7,792.49 | 8,601.39 | False |
| gateway | 100 | 30 | 3000 | 22 | 0 | 99.24 | 93.86 | 765.00 | False |
| gateway | 300 | 30 | 9000 | 0 | 0 | 299.44 | 142.77 | 206.08 | True |
| login | 10 | 30 | 300 | 0 | 0 | 9.97 | 2,244.22 | 2,617.17 | False |
| checkout | 10 | 30 | 300 | 38 | 0 | 8.75 | 4,313.36 | 5,623.94 | False |

Stock/order consistency: {"stock":99718,"orders":263,"expectedStock":99737,"passed":false}.

Only marked, isolated fixture products/users are created. Inventory writes and orders use the fixture product; cleanup verifies markers and deletes only the matching records. The workload has a single stock row and one seeded order history. Broader datasets, long-duration soak tests and multi-node failures require separate verification. No claim of unlimited traffic, zero failures outside measured conditions, or superiority over a resource-matched monolith is established by this suite.
