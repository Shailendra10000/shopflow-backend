# Kubernetes manifests

Two applications, one cluster:

```
client ──▶ svc/shopflow-gateway :80 ──▶ deploy/shopflow-gateway ──▶ svc/shopflow :8080 ──▶ deploy/shopflow
```

| File | Status |
|---|---|
| `shopflow-deployment.yaml` | **reconstruction** of an object that already exists in the cluster — reconcile before applying |
| `shopflow-service.yaml` | **reconstruction**, and narrows access to ClusterIP — read the warning in the file |
| `gateway-deployment.yaml` | new; nothing like it exists yet |
| `gateway-service.yaml` | new |

## Why the service manifests say "reconcile"

`deploy.yml` has always run `kubectl set image deployment/shopflow …` against a Deployment
that someone created by hand on the k3s node. It has never been in version control, so these
files were written from what the application and the pipeline *require*, not from the live
object. Every value marked `RECONCILE` is a guess about your cluster: database host, Kafka
address, the name of the Secret.

Applying a wrong spec over a working Deployment is worse than having no file: a mistyped
secret name is a `CrashLoopBackOff`, not an error message. So diff first:

```bash
sudo k3s kubectl get deploy shopflow -o yaml > /tmp/live-shopflow.yaml
diff /tmp/live-shopflow.yaml k8s/shopflow-deployment.yaml   # expect noise from managed fields
sudo k3s kubectl get svc shopflow -o yaml
```

Take the real values from the live object into these files, commit that, and only then apply.

## Secrets

Nothing secret belongs in this directory. Both passwords come from a Secret the Deployment
references by key:

```bash
sudo k3s kubectl create secret generic shopflow-secrets \
  --from-literal=db-password='<the real password>' \
  --from-literal=jwt-secret="$(openssl rand -base64 32)"
```

`jwt-secret` must be Base64 and at least 32 bytes — `JwtService` builds an HS256 key from it
and rejects anything shorter. Rotating it invalidates every issued token, which is the
intended behaviour but logs everyone out.

If a Secret with these values already exists under another name, change `secretKeyRef.name`
in `shopflow-deployment.yaml` rather than creating a second one.

## Applying

Order matters only in that the gateway needs the service's Service to exist before it can
resolve `http://shopflow:8080` — though it will start regardless and fail per-request until
it can.

```bash
# 1. the service, once its RECONCILE values are real
sudo k3s kubectl apply -f k8s/shopflow-deployment.yaml
sudo k3s kubectl apply -f k8s/shopflow-service.yaml

# 2. the gateway - but see "Not deployable yet" below
sudo k3s kubectl apply -f k8s/gateway-deployment.yaml
sudo k3s kubectl apply -f k8s/gateway-service.yaml

sudo k3s kubectl get pods,svc
```

## One manual step before the gateway can run

The workflow now builds and rolls **both** applications, so the only thing missing is the ECR
repository for the gateway image. Create it once:

```bash
aws ecr create-repository --repository-name shopflow-gateway --region us-east-2
```

Until it exists the pipeline prints a warning, skips the gateway, and deploys the service as
usual — adding the gateway was not allowed to put the service's releases at risk. Applying
`gateway-deployment.yaml` before the first image is pushed gives an `ImagePullBackOff`, so the
order that avoids any red state is:

1. create the ECR repository
2. let a workflow run push the gateway image (it will warn that no Deployment exists yet)
3. apply `gateway-deployment.yaml` and `gateway-service.yaml`
4. the next run rolls it like the service

Steps 2 and 3 can be done in either order; this one just never shows a failing pod.

### How the pipeline treats a missing Deployment

Both rollouts check the Deployment exists before touching it, because `kubectl set image` on a
missing one produces an error that reads like a broken release rather than "the manifest has
not been applied". A missing `shopflow` is fatal; a missing `shopflow-gateway` is a warning,
for exactly as long as it takes to do step 3.

## Image tags and re-applying

The manifests pin `:latest`, which is a bootstrap value. The pipeline replaces it with the
commit-SHA tag on every deploy, so a running pod is normally on `:<sha>`.

Re-applying a manifest therefore **resets the image to `:latest`**. Because the workflow
pushes both tags, that is the same bits as the newest successful build — but it does discard
the pinned SHA, so `kubectl describe` stops telling you which commit is running. Re-apply when
the shape of the Deployment changes, not as a way to deploy code.

## Probe budgets and the rollout timeout

`shopflow`'s `startupProbe` allows 24 × 5s = **120s** for the app to come up, because it takes
~20s on a fast machine and considerably longer on a small instance.

That budget must stay **below** the pipeline's `kubectl rollout status --timeout`, which is
currently `180s`. If you shorten the timeout or lengthen the probe past it, the deploy step
reports failure while the pod is still legitimately starting — a false failure that looks
exactly like a broken release.

The gateway's budget is 12 × 5s = 60s; it has no database or entity manager to initialise.

## What these manifests deliberately do not do

- **No TLS.** The gateway serves plain HTTP. Put a Traefik Ingress with cert-manager in front
  before this is public, and set `spring.cloud.gateway.server.webmvc.trusted-proxies` at the
  same time so forwarded client addresses are honoured.
- **No HorizontalPodAutoscaler.** `ddl-auto=update` makes multiple service replicas race on
  schema changes; scaling should wait for Flyway.
- **No gateway readiness dependency on the service.** Tying them together means a service
  outage also removes the component that would return a useful error.
- **No PodDisruptionBudget or anti-affinity.** Single-node cluster; neither does anything.
- **No database in the cluster.** `DB_URL` points at whatever you already run.
