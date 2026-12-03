# Local stable API ingress

Start the existing cluster, then the proxy:

```powershell
minikube start
docker compose -f edge/compose.yaml up -d
```

Use `http://127.0.0.1:8090`. Port 18090 is an alias of the same proxy for
reproducing the benchmark reports. Both use HAProxy -> Minikube NodePort 30090
-> gateway Service -> ready gateway pods. The local path does not need
`minikube tunnel`; do not start a second listener on port 8090.

Stats are at `http://127.0.0.1:18404/stats`. HAProxy admits 128 simultaneous
backend requests, with bounded queues and waits. Its base retry budget remains
one; GET requests alone use `http-request set-retries 3` for connection failure,
an empty response or 503. The extra bounded read attempts cover the brief
endpoint-removal race after a gateway process crash. See
[HAProxy's per-request retry controls](https://www.haproxy.com/documentation/haproxy-configuration-tutorials/reliability/retries/).
Writes may be retried only before a connection has been established;
an ambiguous stock/order write is not replayed.
Kubernetes Services distribute connections to ready pods, and HPA controls pod
counts. Client connections remain alive, but `http-server-close` opens a fresh
backend connection per request. Internal Java pools use the separate
[bounded five-second reuse policy](../docs/HTTP_CONNECTIONS.md).

The proxy uses 192.168.49.200 on the existing local `minikube` Docker network
(192.168.49.0/24), leaving the node's reserved .2 address free across Docker
restarts. Adapt the address if a different Minikube subnet is used. This is a
local single-node ingress; it does not provide multi-node failover by itself.
