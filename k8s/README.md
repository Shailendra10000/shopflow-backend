# Kubernetes manifests

```
                  ┌─ :8080 ─────────────────────────▶ svc/shopflow ──▶ deploy/shopflow ──▶ postgres
client ──▶ node ──┤                                        ▲                               kafka
                  └─ :80 ─▶ traefik ─▶ ingress ─▶ svc/shopflow-gateway ─▶ deploy/shopflow-gateway
                            (kube-system)             (ClusterIP)
```

| File | State |
|---|---|
| `shopflow-deployment.yaml` | reconciled against the live object — applying is a no-op |
| `shopflow-service.yaml` | reconciled — `LoadBalancer`, port 8080, nodePort 32311 |
| `gateway-deployment.yaml` | new |
| `gateway-service.yaml` | `ClusterIP` — **not** LoadBalancer, see below |
| `gateway-ingress.yaml` | new — Traefik serves the gateway on port 80 |

## Why the gateway is not a LoadBalancer

The first version of `gateway-service.yaml` asked for `type: LoadBalancer` on port 80. That can
never work here, and the symptom is a Service stuck at `EXTERNAL-IP <pending>` rather than an
error. k3s runs Traefik as its ingress controller, and Traefik's own LoadBalancer already owns
both ports:

```
$ kubectl get svc -n kube-system traefik
traefik  LoadBalancer  10.43.205.248  172.31.46.38  80:31162/TCP,443:30720/TCP
```

A second LoadBalancer wanting port 80 leaves svclb unable to bind it. The gateway therefore
sits behind Traefik: its Service is `ClusterIP`, and `gateway-ingress.yaml` routes `/` to it.

The Ingress hands over **everything** rather than listing `/auth`, `/products` and `/orders`.
Routing is the gateway's job, and duplicating it would mean changing every future route in two
places. It is also where TLS belongs — add a `host:` and a `tls:` block when there is a domain,
which is why the gateway itself only serves plain HTTP.

Note that `kubectl get svc` shows only the `default` namespace, so Traefik does not appear in
it. Use `kubectl get svc -A` when something is unexpectedly `<pending>`.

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
kubectl apply -f k8s/gateway-deployment.yaml \
              -f k8s/gateway-service.yaml \
              -f k8s/gateway-ingress.yaml
kubectl get pods,svc,ingress -l app=shopflow-gateway
```

The Service should read `ClusterIP` with no external IP — that is correct, Traefik provides the
public address. Test from the node first, then from outside:

```bash
curl -i http://localhost/products          # through traefik -> ingress -> gateway -> service
curl -i http://3.17.69.212/products        # the same, from the internet
```

**4. Let the ALB reach port 80.** Public traffic does not arrive at the instance directly — it
comes through an Application Load Balancer, and the instance's security group is managed in
Terraform. Two rules there, and both matter:

- **Allow 80 from the ALB's security group, not from the internet.** `0.0.0.0/0` on the node
  would make the ALB bypassable, which defeats having one.
- **Do not change the target group's `port` from 8080 to 80.** That attribute forces the target
  group to be replaced, which collides with its fixed `name` and with the listener that
  references it. Change the `port` on the `aws_lb_target_group_attachment` instead: an
  attachment's port overrides the target group's for that target, so the plan is a
  re-registration rather than a rebuild.

Also check the target group's **health check** before switching. If it names port 8080
explicitly it will keep probing the service directly and will break in step 5 below; if it uses
`traffic-port` it follows the attachment to 80 automatically. On port 80 the check reaches the
*gateway's* `/actuator/health`, which is deliberately independent of whether the service behind
it is up — see the note in `gateway-deployment.yaml`.

**5. Close the side doors**, once ALB → 80 → gateway is healthy:

- remove the security-group rules that expose 8080, both from a home IP and from the ALB
- change `shopflow-service.yaml` from `LoadBalancer` to `ClusterIP`, so the service is only
  reachable through the gateway

Until step 5, the front door has an open side door: the service answers on 8080 regardless of
the gateway.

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

## The stateful pieces

`postgres-statefulset.yaml`, `postgres-service.yaml`, `kafka-deployment.yaml` and
`kafka-service.yaml` were captured from the live objects on 2026-12-06. Each file's header
records what is deliberate and what is a liability; the two that matter most:

**Kafka keeps nothing.** There is no volume, so the log directory is in the container's
writable layer. Every restart loses every topic, message and consumer offset — and the pod has
already restarted twice. Acceptable while `order-placed` events are a demonstration; not
acceptable the moment anything depends on them being durable. Kafka also has
`resources: {}`, so nothing bounds its memory on a single-node cluster.

**The database's volume can be destroyed by one command.** The PersistentVolume's reclaim
policy is `Delete`:

```
$ kubectl get pv
pvc-ff1c53ec...   5Gi   RWO   Delete   Bound   default/data-postgres-0   local-path
```

So `kubectl delete pvc data-postgres-0` destroys the data immediately. The StatefulSet's
`persistentVolumeClaimRetentionPolicy: Retain` is the only thing standing between
`kubectl delete statefulset postgres` and the same outcome. The storage class also has
`ALLOWVOLUMEEXPANSION=false`, so the 5Gi cannot be grown in place.

### The backup

`postgres-backup-cronjob.yaml` dumps the database nightly at 03:00 UTC and uploads it to S3.
It is the only thing here that protects the *contents* rather than the shape, which matters
because `local-path` keeps the data on one instance's disk.

**It needs two one-time steps before it does anything**, and is written to fail loudly rather
than appear to work:

```bash
# 1. a bucket, versioned so an overwrite is recoverable
aws s3 mb s3://shopflow-backups-944870884752 --region us-east-2
aws s3api put-bucket-versioning --bucket shopflow-backups-944870884752 \
  --versioning-configuration Status=Enabled
```

2. `s3:PutObject` on that bucket for the **instance role**, in `shopflow-infra`. No credentials
   go in the cluster: `ec2.tf` already sets `http_put_response_hop_limit = 2`, which is what
   lets a pod reach the instance metadata service and assume the node's role.

Then set `S3_BUCKET` in the manifest and apply it. Force a run without waiting for 03:00:

```bash
kubectl create job --from=cronjob/postgres-backup backup-test-1
kubectl logs job/backup-test-1 --all-containers
```

Retention belongs in an **S3 lifecycle rule**, not in the job. Deleting old dumps from a cron
job means granting it delete permission on the bucket — the one permission you least want a
compromised pod to hold.

The restore procedure is in the manifest's header, and it was run end to end before the file
was committed: dumped from one postgres:16, restored into an empty one, row counts matched.

The durable answer remains managed Postgres, or a storage class backed by a volume that
outlives the instance. A nightly dump bounds how much you can lose; it does not stop you
losing a day.

## Still not in version control

- **`inventory-service`** and **`notification-service`** — presumably built from their own
  repositories, but nothing here records how they are deployed.
- **Traefik** and the rest of `kube-system` — k3s manages those, so they are reproduced by
  reinstalling k3s rather than by a manifest here.
