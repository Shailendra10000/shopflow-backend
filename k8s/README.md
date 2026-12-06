# Kubernetes manifests

```
client ──▶ svc/shopflow :8080 (LoadBalancer) ──▶ deploy/shopflow ──▶ postgres, kafka, inventory-service
                                                        ▲
           svc/shopflow-gateway :80 ──▶ deploy/shopflow-gateway ──┘   (not deployed yet)
```

| File | State |
|---|---|
| `shopflow-deployment.yaml` | reconciled against the live object — applying is a no-op |
| `shopflow-service.yaml` | reconciled — `LoadBalancer`, port 8080, nodePort 32311 |
| `gateway-deployment.yaml` | new; nothing like it exists in the cluster yet |
| `gateway-service.yaml` | new |

The two `shopflow` files were originally written blind and marked `RECONCILE`, because the
Deployment had been created by hand on the node and was in no commit. They were corrected
from `kubectl get … -o yaml` on 2026-12-06 and now reproduce what is actually running.

Confirm before trusting that claim:

```bash
kubectl diff -f k8s/shopflow-deployment.yaml
kubectl diff -f k8s/shopflow-service.yaml
```

One correction worth knowing about: the first version of `shopflow-service.yaml` declared
`ClusterIP`. The live Service is a `LoadBalancer`, so applying it would have cut off external
access to the API. That is why these files carried warnings until they had been checked.

## The cluster, as it actually is

| Workload | Address pods use |
|---|---|
| `shopflow` | `shopflow:8080`, also node port 8080 externally |
| `postgres-0` (StatefulSet, headless svc) | `postgres:5432` |
| `kafka` | `kafka:9092` |
| `inventory-service` | `inventory-service:8081` |
| `notification-service` | no Service — presumably a Kafka consumer only |

Secrets, by name (values are not in this repo and must not be):

| Secret | Key | Used for |
|---|---|---|
| `shopflow-db` | `DB_PASSWORD` | database password |
| `shopflow-jwt` | `JWT_SECRET` | HS256 signing key |
| `ecr-pull` | — | pulling images from ECR, via the default ServiceAccount |

Because `ecr-pull` is attached to the ServiceAccount rather than named in a pod spec, neither
Deployment lists `imagePullSecrets` and the gateway inherits the same behaviour.

To rotate a secret rather than re-create it:

```bash
kubectl create secret generic shopflow-jwt \
  --from-literal=JWT_SECRET="$(openssl rand -base64 32)" \
  --dry-run=client -o yaml | kubectl apply -f -
kubectl rollout restart deployment/shopflow
```

Rotating `JWT_SECRET` invalidates every issued token — intended, but it logs everyone out.

## Getting the gateway running

Three one-time steps, in this order, so nothing ever shows a failing pod:

**1. Create its ECR repository.**

```bash
aws ecr create-repository --repository-name shopflow-gateway --region us-east-2
```

**2. Let the deploy role push to it.** The `shopflow-github-deploy` policy currently allows
ECR writes to the `shopflow` repository only — run #12 failed on exactly this. Widen the
resource to cover both, for example:

```
arn:aws:ecr:us-east-2:944870884752:repository/shopflow*
```

**3. Apply the manifests** once a run has pushed an image:

```bash
kubectl apply -f k8s/gateway-deployment.yaml -f k8s/gateway-service.yaml
kubectl get pods -l app=shopflow-gateway
curl -i http://<node-ip>/products        # the gateway answers on port 80
```

From then on the pipeline rolls the gateway automatically, like the service.

Until steps 1 and 2 are done, every run prints a warning, skips the gateway, and deploys the
service as normal — adding the gateway was not allowed to put the service's releases at risk.

### How the pipeline treats a missing Deployment

Both rollouts check the Deployment exists before touching it, because `kubectl set image` on a
missing one produces an error that reads like a broken release rather than "the manifest has
not been applied". A missing `shopflow` is fatal; a missing `shopflow-gateway` is a warning,
for exactly as long as it takes to do step 3.

## Image tags and re-applying

The manifests pin `:latest`, which is a bootstrap value. The pipeline replaces it with the
commit-SHA tag on every deploy, so a running pod is normally on `:<sha>` — currently
`e8be716`.

Re-applying therefore **resets the image to `:latest`**. Because the workflow pushes both
tags that is the same bits as the newest successful build, but it discards the record of which
commit is running. Re-apply when the shape of the Deployment changes, not to ship code.

## Improvements not applied

These would change production, so they are listed rather than slipped into the files. Each is
a deliberate, separate decision:

- **Security hardening on the service.** The gateway runs as uid 1001 with a read-only root
  filesystem, `allowPrivilegeEscalation: false` and all capabilities dropped; this was verified
  by running the image that way. The service has no `securityContext` at all. Adding one is
  low risk — the image already declares `USER shopflow` — but needs testing against a read-only
  filesystem before being applied.
- **`DEPLOY_ENV` and `APP_VERSION` are unset on the service**, which is why its ECS logs read
  `service.environment: local` and `service.version: unknown`. Setting `DEPLOY_ENV=production`,
  and `APP_VERSION` to the image tag, would make a log line attributable to an exact build.
- **`-Xmx768m` vs `MaxRAMPercentage`.** The service pins a fixed heap against its 1Gi limit;
  the gateway uses `-XX:MaxRAMPercentage=75`, which adapts if the limit changes. The fixed
  value needs manual updating whenever the limit moves.
- **The startup budget exceeds the rollout timeout.** The service allows 300s to start while
  the pipeline waits 180s, so a genuinely slow start would be reported as a failed deploy. It
  has not happened — startup is ~20s — but the two numbers should agree.
- **`ClusterIP` for the service**, once the gateway is proven to be carrying traffic.

## Still not in version control

This directory covers the two applications in this repository. The rest of the cluster does
not exist in any commit:

- **`postgres-0`** — a StatefulSet with a PersistentVolumeClaim. This is the one that matters:
  losing it means losing the definition of where your data lives.
- **`kafka`**, **`inventory-service`**, **`notification-service`** — the last two are presumably
  built from their own repositories, but nothing here records how they are deployed.

The same risk that made this directory necessary still applies to those. Capturing them is a
matter of `kubectl get statefulset postgres -o yaml` and so on, minus the server-populated
fields.
