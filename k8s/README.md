# Local Kubernetes autoscaling

Each application has its own CPU-based HorizontalPodAutoscaler:
`api-gateway`, `product-service`, `inventory-service`, `user-service`, and
`order-service`.

All five applications use the requested replica policy:

- `product-service` and `api-gateway` keep 3 warm replicas for sudden catalog
  bursts. `inventory-service`, `order-service` and `user-service` scale from 2
  to 3; this preserves a ready peer while HPA starts another JVM.
- Target average CPU utilization: 15% for `product-service` and `api-gateway`,
  and 70% for `inventory-service`, `order-service` and `user-service` (250m
  CPU request per Pod).
- Scale-up stabilization: 0 seconds. The two catalog-path services are already
  at their 3-Pod ceiling; other services add at most 1 Pod per 5 seconds.
- Scale-down stabilization: 60 seconds; at most 1 removed Pod per 60 seconds.

`scripts/Configure-AutoscalingMetrics.ps1` changes the local Minikube addon
from 60-second to 15-second sampling. It updates the node's addon manifest as
well as the Deployment so addon reconciliation retains the setting. Deployment
scripts reapply this setting after enabling the addon. Metrics collection,
HPA reconciliation and JVM startup still take time; reserve capacity is necessary
for a sudden spike. The earlier 60-second test results remain historical results.
The collector now reserves 300m CPU, has a 1 CPU/256Mi limit, a 12-second kubelet
request timeout and five-second probe timeouts. Its existing cluster-critical
priority is retained. `Configure-FastHpaController.ps1` sets the local controller
sync period to five seconds and its CPU reservation to 500m. It stages the local
static-Pod manifest outside the watched directory, replaces it atomically and
checks the updated controller's readiness, restoring the prior manifest on failure.
Deployment scripts reapply this machine-local setting after Minikube starts.
The metrics-server project recommends a sampling interval no lower than 15 seconds:
[metrics-server FAQ](https://github.com/kubernetes-sigs/metrics-server/blob/master/FAQ.md).
The HPA controller itself syncs every five seconds. This shortens controller
reaction time but does not remove application startup or node-capacity limits;
the December 1 burst tests still recorded dropped arrivals and over-one-second
tail latency. See [current capacity results](../benchmarks/CURRENT_STATUS.md).

The Kubernetes Services automatically include new ready Pods. Applications scale
independently according to their own CPU usage, not the total request count.
Existing connections may continue using the same Pod, so traffic need not be
distributed exactly equally.

For the stable local API at localhost:8090, start the [HAProxy ingress](../edge/README.md)
after Minikube. It uses the gateway's pinned NodePort 30090 and avoids the SSH
tunnel used by `minikube tunnel` on this Windows/Docker setup.

## Prerequisites

- Docker Desktop and the existing Minikube cluster must be running.
- MySQL runs as `StatefulSet/mysql`, accessed at `mysql:3306`, with a 2 GiB PVC.
  The `ecommerce` schema must be migrated before starting the application pods.
  See [database migration](../database/README.md). The original host database
  is retained separately.
- The `ecommerce-secrets` Secret in `default` must contain `db-password`,
  `jwt-access-secret`, and `jwt-refresh-secret`.
- All five application images must be loaded into Minikube because the
  Deployments use `imagePullPolicy: Never`.
- Allow enough node capacity: ten minimum application Pods request a total
  of 2.5 CPU and 3072 MiB RAM; fifteen maximum Pods request 3.75 CPU and
  4608 MiB RAM. Business services request 320 MiB each and the gateway requests
  256 MiB; application containers have 512 MiB memory limits.
  Explicit 128 MiB JVM heaps and G1 avoid sizing fifteen JVMs independently
  against an overcommitted node. Metaspace/direct-memory bounds are also set.
  Kubernetes system components need additional resources.
  MySQL additionally requests 250m CPU/256 MiB and has a 1.5 CPU/768 MiB limit.
  Monitoring requests 150m CPU/256 MiB. Check actual node allocation before
  assuming every service can reach its maximum replicas simultaneously.

The per-service ceiling permits fifteen JVMs; it does not guarantee that all
fifteen can run at their actual peak memory on this 7 GiB node. Earlier tests
reproduced whole-node memory pressure at high replica counts. Check measured
headroom under combined load; requests are scheduling reservations, not actual
usage or the sum of container memory limits. Rolling updates use
maxSurge=1/maxUnavailable=0 and deployment scripts roll applications sequentially.
This single-node
development cluster does not supply node failure redundancy.

## Enable autoscaling

Run from the repository root in PowerShell, targeting the local cluster:

```powershell
minikube start
./scripts/Deploy-Performance.ps1
kubectl --context=minikube top pods
kubectl --context=minikube get hpa
```

To apply only HPA policy changes without reapplying Deployments:

```powershell
Get-ChildItem k8s/*-hpa.yaml | ForEach-Object {
    kubectl --context=minikube apply -f $_.FullName
}
```

The Deployment manifests set replicas to the respective HPA minimum for initial setup. Reapplying them
can temporarily reset a replica count already managed by HPA. Use the HPA-only
command above for policy updates.

## Verify under load

Send concurrent requests through the gateway to the service being measured.
For product reads, use `/api/v1/products/paged?page=0&size=20`. Keep the load
running long enough for CPU metrics and the HPA stabilization window to respond.
Authentication is required for protected user and order endpoints; successful
order creation changes stock and should use dedicated test data.

A manual read-only product test sends requests through the gateway with 16
concurrent clients for 150 seconds:

```powershell
kubectl --context=minikube apply -f scripts/product-autoscaling-load.yaml
kubectl --context=minikube logs -f job/product-autoscaling-load
```

The Job is automatically cleaned up ten minutes after completion. To repeat it
sooner, delete only this test Job before applying it again:

```powershell
kubectl --context=minikube delete job product-autoscaling-load --ignore-not-found
```

In separate terminals:

```powershell
kubectl --context=minikube get hpa -w
kubectl --context=minikube get pods -w
kubectl --context=minikube top pods
kubectl --context=minikube get endpointslices
```

Confirm CPU targets show numbers rather than `<unknown>`, the loaded service
grows toward its configured maximum, and its EndpointSlices contain the new Pod
addresses. After stopping load, allow one to two minutes for scale-down.
Low CPU usage will not trigger scaling even if request volume increases.

Application shutdown includes a ten-second preStop delay for endpoint changes
to propagate, followed by Spring's graceful shutdown, within a 45-second grace period.
Application CPU requests remain 250m per Pod. The updated manifests omit per-Pod
CPU quotas to allow short bursts without CFS throttling; the JVM still reports
two processors to bound its worker sizing. The local node retains its ten-core
aggregate quota. Memory remains limited and controlled by memory-only VPA.
Startup and readiness checks run every two seconds; readiness needs
five consecutive failures before removing a previously ready instance. Application
readiness still waits for Spring's runners and configured dependencies; these
changes do not bypass initialization or guarantee instantaneous scaling.

Each application also has a PodDisruptionBudget retaining at least two ready
replica during voluntary evictions (for example a drain). This does not protect
against a node crash, direct Pod deletion or HPA scale-down. Rolling updates use
their separate zero-unavailable strategy. Both deployment scripts apply these
budgets. See the [Kubernetes PDB documentation](https://kubernetes.io/docs/tasks/run-application/configure-pdb/).

If scaling fails, inspect:

```powershell
kubectl --context=minikube describe hpa
kubectl --context=minikube get events --sort-by=.lastTimestamp
kubectl --context=minikube get pods -n kube-system
```

See [monitoring and runtime tuning](../monitoring/README.md) and
[repeatable benchmarks](../benchmarks/README.md) for the performance profile,
Redis cache, monitoring dashboards and fair comparison protocol.

Missing metrics, insufficient node capacity, unavailable local images, and
unready application Pods must be resolved before scaling can be demonstrated.
