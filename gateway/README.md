# shopflow-gateway

Single entry point in front of the ShopFlow service. Spring Cloud Gateway, servlet flavour.

```
client ──▶ shopflow-gateway :8080 ──▶ shopflow :8090 ──▶ inventory-service :8081
             mints trace.id              adopts trace.id        (not exposed)
```

## Why it is built this way

**A standalone project, not a Maven module.** The service's `Dockerfile` and
`.github/workflows/deploy.yml` both assume `pom.xml` sits at the repository root. Turning the
repository into an aggregator would break both for no benefit, since the gateway is built and
deployed as its own application anyway.

**`spring-cloud-starter-gateway-server-webmvc`, not the reactive starter.** The service it
fronts is Spring MVC and the code around it is blocking. Pulling in WebFlux for the gateway
alone would mean maintaining two concurrency models for one proxy.

**Spring Cloud `2025.1.5` (Oakwood).** That is the release train that supports Boot 4.1.x,
which is what the service uses. `2026.0.x` exists but targets a newer Boot.

**Routes in YAML, trace id in Java.** Routes are configuration — they change more often than
code, and one readable block makes the exposed surface obvious. The only Java is the part that
cannot be declared: minting an id.

## Routes

| Path | Goes to |
|---|---|
| `/auth/**`, `/products/**`, `/orders/**` | `${SHOPFLOW_URI}` |
| `/actuator/health`, `/actuator/prometheus` | the gateway itself |
| anything else | `404`, never forwarded |

Explicit prefixes rather than a `/**` catch-all, so the exposed surface equals the API the
service documents. **inventory-service is deliberately not routed**: it is an internal
dependency that shopflow calls, so publishing `/stock/**` at the edge would add attack surface
nobody asked for.

## Correlation

`RequestCorrelationFilter` is the first filter in the chain. Per request it:

1. reuses the caller's `X-Request-Id` if it matches `[A-Za-z0-9._-]{1,64}`, otherwise mints 32
   hex characters (a W3C trace-id shape, so adopting OpenTelemetry later keeps the format);
2. puts `trace.id`, `http.request.method` and `url.path` into the MDC, so the gateway's ECS
   logs carry them;
3. writes the id onto the **forwarded** request, so shopflow's own filter adopts the same id
   instead of inventing a second one;
4. echoes it back as `X-Request-Id` so a caller can quote it in a bug report;
5. clears the MDC in a `finally` block — Tomcat pools threads.

The result is one `trace.id` across both services' logs:

```bash
kubectl logs deployment/shopflow-gateway | jq -r 'select(.trace.id=="<id>")'
kubectl logs deployment/shopflow         | jq -r 'select(.trace.id=="<id>")'
```

## Configuration

| Variable | Default | Notes |
|---|---|---|
| `SERVER_PORT` | `8080` | gateway's own port |
| `SHOPFLOW_URI` | `http://localhost:8090` | in k8s, `http://shopflow:8080` |
| `DEPLOY_ENV` | `local` | ECS `service.environment` |
| `APP_VERSION` | `unknown` | ECS `service.version` |
| `SPRING_PROFILES_ACTIVE` | *(none)* | `local` or `dev` for plain-text logs |

Timeouts are set under `spring.http.client`, because the proxy uses Boot's
`RestClient.Builder` (see `restClientProxyExchange`): `connect-timeout: 2s`,
`read-timeout: 10s`, `redirects: dont-follow`. The read timeout allows for `POST /orders`
spending up to ~3.6s in shopflow's inventory retry budget before it touches the database.
Redirects are not followed because a `Location` belongs to the caller, not to the proxy.

## Running

The service defaults to port 8080, so move it aside when running both locally:

```bash
# terminal 1 - the service on 8090
SERVER_PORT=8090 DB_PASSWORD=... JWT_SECRET=$(openssl rand -base64 32) \
  SPRING_PROFILES_ACTIVE=local ./mvnw spring-boot:run

# terminal 2 - the gateway on 8080
SPRING_PROFILES_ACTIVE=local ../mvnw -f pom.xml spring-boot:run

# then talk only to the gateway
curl -i localhost:8080/products
curl -i -H 'X-Request-Id: my-trace-1' localhost:8080/products
```

```bash
# tests (no Docker, no database - the upstream is a JDK HttpServer stub)
./mvnw -f gateway/pom.xml test

# image, built from the repository root
docker build -f gateway/Dockerfile -t shopflow-gateway .
```

## Not done yet

- **No TLS.** Terminate it here or at an Ingress before this is public.
- **No rate limiting.** Spring Cloud Gateway's `RequestRateLimiter` wants Redis to be correct
  across replicas, and Redis is not in this stack yet. A per-instance limiter would silently
  multiply the limit by the replica count.
- **The JWT is not checked at the edge.** shopflow validates it, which is the layer that must
  not be bypassable. Adding an edge check would need the gateway to hold `JWT_SECRET` too, and
  is only worth it to shed invalid traffic earlier — never as a replacement for the service's
  own check.
- **No retries or circuit breaker** on the forwarded call. shopflow already breaks the circuit
  around inventory-service; adding a second breaker here would need care not to retry a
  non-idempotent `POST /orders`.
- **Not deployed.** `.github/workflows/deploy.yml` builds only the service, and there is no
  k8s manifest for the gateway in this repository.
