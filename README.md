# ShopFlow

A Spring Boot e-commerce backend built as a learning project: JWT authentication, a product
catalog, and an order-placement flow that handles the things a real order endpoint has to
handle — price snapshots, concurrency-safe stock, resilient calls to a flaky dependency,
domain events, and consistent error responses.

The source is deliberately over-commented (`// NEW:`, `// CHANGED:`) so each layer can be read
as the step that introduced it.

---

## Tech stack

| Concern | Choice |
|---|---|
| Framework | Spring Boot 4.1.1 (`spring-boot-starter-webmvc`) |
| Language | Java 17 (`pom.xml`); Docker image builds/runs on Temurin 21 |
| Build | Maven (wrapper included — `./mvnw`) |
| Persistence | Spring Data JPA + Hibernate, PostgreSQL |
| Security | Spring Security (stateless) for authorization |
| Tokens | **JJWT** (`io.jsonwebtoken` 0.12.5), HS256 — signing *and* verification |
| Resilience | Resilience4j 2.4.0 — `@CircuitBreaker` + `@Retry` (via `spring-boot-starter-aspectj`) |
| Messaging | Spring for Apache Kafka (`spring-boot-starter-kafka`) |
| Validation | Jakarta Bean Validation (`spring-boot-starter-validation`) |
| Observability | Spring Boot Actuator + Micrometer → Prometheus |
| Logging | Logback + Boot's native structured logging → ECS JSON (no extra dependency) |
| JSON | Jackson 3 (`tools.jackson.databind`, the Boot 4 default) |
| Container / CI | Multi-stage Dockerfile, GitHub Actions → AWS ECR → k3s on EC2 |

---

## Architecture

```
                    ┌─────────────────────────────────────────┐
  Authorization:    │  Spring Security filter chain           │
  Bearer <jwt>  ───▶│    CorsFilter                           │
                    │    JwtAuthFilter  ──▶ JwtService (JJWT) │  verify HS256, read sub + role
                    │    AuthorizationFilter (hasRole, etc.)  │  403 / 401
                    └──────────────────┬──────────────────────┘
                                       ▼
                    Controller ──▶ Service ──▶ Repository ──▶ PostgreSQL
                                      │
                                      ├──▶ InventoryClient ──▶ inventory-service   (CB + retry)
                                      └──▶ OrderEventPublisher ──▶ Kafka "order-placed"

  Any exception ──▶ GlobalExceptionHandler ──▶ RFC 9457 ProblemDetail JSON
```

**Division of labour worth knowing:** JJWT does all token cryptography (sign + verify).
Spring Security never parses the token — `JwtAuthFilter` hands it a finished `Authentication`,
and Spring Security's job is the filter chain, URL authorization, status-code translation,
BCrypt password hashing, and the stateless/CORS/header policy.

---

## Project structure

```
src/main/java/com/shopflow/
├── ShopflowDemoApplication.java
├── config/
│   ├── SecurityConfig.java          filter chain, URL rules, CORS, BCrypt bean
│   ├── JwtAuthFilter.java           Bearer header ─▶ SecurityContext (+ user.name in MDC)
│   ├── RequestCorrelationFilter.java  trace id in MDC + one access-log line per request
│   └── CircuitBreakerLogging.java   logs every breaker state transition
├── controller/   AuthController, ProductController, OrderController
├── service/      UserService, ProductService, OrderService, JwtService,
│                 CustomUserDetailsService
├── repository/   UserRepository, ProductRepository, OrderRepository, OrderItemRepository
├── entity/       User, Product, Order, OrderItem
├── dto/          request/response DTOs (entities are never exposed directly)
├── client/
│   ├── InventoryClient.java         RestClient + @Retry + @CircuitBreaker
│   └── SimpleCircuitBreaker.java    hand-rolled breaker, fully commented out —
│                                    kept as the "before" of the Resilience4j step
├── messaging/    OrderPlacedEvent (record), OrderEventPublisher
├── exception/    domain exceptions + GlobalExceptionHandler
└── security/     CurrentUser (immutable record: username + roles)
```

---

## API

| Method | Path | Access | Returns |
|---|---|---|---|
| `POST` | `/auth/register` | public | `201` + `UserResponseDTO` |
| `POST` | `/auth/login` | public | `200` + raw JWT string, or `401` |
| `GET` | `/products` | public | `200` + list |
| `GET` | `/products/{id}` | public | `200`, or `404` |
| `POST` | `/products` | `ADMIN` | `201` + created product |
| `DELETE` | `/products/{id}` | `ADMIN` | `204`, or `404` |
| `POST` | `/orders` | authenticated | `201`, or `200` + `Idempotent-Replay: true` on a retry |
| `GET` | `/orders` | `ADMIN` | `200` + all orders |
| `GET` | `/orders/my` | authenticated | `200` + caller's orders |
| `GET` | `/orders/{id}` | authenticated | `200` if owner or admin, else `404` |
| `POST` | `/orders/{id}/cancel` | authenticated, **owner only** | `200` + the order, `404` if not yours, `409` if not cancellable |
| `GET` | `/actuator/health`, `/actuator/prometheus` | public | probes + metrics |

`GET /orders/{id}` deliberately answers `404` — not `403` — for someone else's order, so the
response does not reveal that the order exists.

### Example

```bash
# register + log in
curl -X POST localhost:8080/auth/register \
  -H 'Content-Type: application/json' \
  -d '{"username":"alice","password":"hunter2hunter2"}'

TOKEN=$(curl -s -X POST localhost:8080/auth/login \
  -H 'Content-Type: application/json' \
  -d '{"username":"alice","password":"hunter2hunter2"}')

# place an order
curl -X POST localhost:8080/orders \
  -H "Authorization: Bearer $TOKEN" \
  -H 'Content-Type: application/json' \
  -d '{"items":[{"productId":1,"quantity":2}]}'
```

### Validation rules

| DTO | Rules |
|---|---|
| `RegisterRequestDTO` | username 3–50 chars, password 8–72 chars (72 = BCrypt's input limit) |
| `ProductRequestDTO` | name not blank, price positive |
| `OrderRequestDto` | `items` non-empty, each item cascaded with `@Valid` |
| `OrderItemRequestDTO` | `productId` not null, `quantity` ≥ 1 |

---

## The order flow

`OrderService.createOrder()` is the centre of the project. It is `@Transactional`, and it layers
four independent concerns:

**1. Price snapshot.** `OrderItem`'s constructor copies `product.getPrice()` into its own
`unitPrice` column. A later price change cannot rewrite order history.

**2. Resilient dependency call.** `InventoryClient` pre-checks stock against an external
`inventory-service` over `RestClient` with 1-second connect and read timeouts, wrapped in
`@Retry` + `@CircuitBreaker`. Retries ignore `CallNotPermittedException`, so an open breaker
fails fast instead of being retried. The fallback throws `InventoryUnavailableException` → `503`.

```properties
sliding-window-size=6     minimum-number-of-calls=3    failure-rate-threshold=50
wait-duration-in-open-state=10s    permitted-number-of-calls-in-half-open-state=1
retry: max-attempts=3, wait-duration=200ms
```

**3. Authoritative local stock.** The sellable count lives in *our* `products` table.
`Product.decreaseStock()` is the only way to reduce it and refuses to go negative, so the
invariant is enforced by the entity rather than by whoever remembers to check.

**4. Optimistic locking.** `Product` carries an `@Version` column, so Hibernate issues
`UPDATE products SET stock=?, version=version+1 WHERE id=? AND version=?`. The save uses
`saveAndFlush`, which forces that SQL **before** the Kafka publish — so two concurrent orders
for the last unit produce a `409`, not an oversold product with an event already on the wire.

Finally `OrderEventPublisher` sends an `OrderPlacedEvent` (keyed by order id) to the
`order-placed` topic and logs the resulting partition and offset from the async callback.

### Retrying an order safely

`POST /orders` accepts an optional `Idempotency-Key` header. Send the same key again and you
get the original order back — `200` with `Idempotent-Replay: true` — instead of a second one.

```bash
KEY=$(uuidgen)
curl -X POST localhost:8080/orders -H "Authorization: Bearer $TOKEN" \
  -H "Idempotency-Key: $KEY" -H 'Content-Type: application/json' \
  -d '{"items":[{"productId":1,"quantity":1}]}'      # 201
curl -X POST ... -H "Idempotency-Key: $KEY" ...       # 200, same order id, stock unchanged
```

Four things make it actually safe rather than approximately safe:

- **A unique constraint on `(user_id, idempotency_key)`, not a lookup in Java.** Two concurrent
  retries both pass a "does this key exist?" read, so the database has to be what refuses the
  second insert. `OrderPlacementService` catches the violation and returns the winner's order.
- **Scoped to the user.** A constraint on the key alone would let one customer replay another's
  key and be handed their order.
- **A fingerprint of the items.** Reusing a key for a *different* order is a client bug, so it
  gets `409` rather than a plausible-looking success. The fingerprint is over sorted
  `productId:quantity` pairs, so re-ordering the items in the body is still the same request.
- **The key is optional.** No existing caller breaks; clients opt in. Orders placed without one
  store `NULL`, and Postgres permits any number of NULLs in a unique index.

A malformed key is rejected with `400` rather than ignored — a client that sent a bad key and
got a `201` would believe its retries were being deduplicated when they were not.

### Cancelling an order

`POST /orders/{id}/cancel`, with an optional body `{"reason": "OUT_OF_STOCK"}`, moves an order from `PLACED` to
`CANCELLED`, records when and why, puts each line's quantity back on its product, and notifies
the customer through notification-service. Every order response now carries `status`
(`PLACED`, `SHIPPED`, `DELIVERED` or `CANCELLED`), plus `cancelledAt` and `cancelReason`, which
are `null` unless the order is cancelled.

```bash
curl -X POST localhost:8080/orders/42/cancel -H "Authorization: Bearer $TOKEN" \
  -H "Content-Type: application/json" -d '{"reason":"OUT_OF_STOCK"}'
```

- **The reason is a code, and optional.** It must be one of `CUSTOMER_REQUEST`, `OUT_OF_STOCK`
  or `FRAUD_SUSPECTED`. No body, `{}`, or `"reason": null` means `CUSTOMER_REQUEST`. Anything
  else, including lower case, gives `400` listing the accepted values. The code is stored in
  `orders.cancel_reason` and the time in `orders.cancelled_at` (`timestamptz`). Both are written
  once and never changed, so they serve as the audit record.
- **Older rows still load.** For a short time production accepted free-text reasons.
  `CancellationReason.fromStored()` reads any stored value that isn't a code as `CUSTOMER_REQUEST`, so
  those orders load instead of failing with a 500. All of them came through the customer endpoint,
  so that reading is accurate.
- **Owner only.** Admins too get `404` for an order that isn't theirs. They can read any order
  but not cancel it. As with `GET`, "not yours" and "doesn't exist" give the same answer.
- **Only before it ships.** `CANCELLED`, `SHIPPED` and `DELIVERED` give `409`. Nothing sets
  `SHIPPED`/`DELIVERED` yet; the rule is ready for when fulfilment does.
- **Stock comes back once.** `Order.cancel()` refuses a second cancel. Two that run at the same
  moment both read `PLACED`, but `Order` has a `@Version`, so only one `UPDATE` succeeds. The
  other's transaction, stock included, rolls back, and the caller gets `409`.
- **The notification waits for the commit.** The service raises an in-process
  `OrderCancellation`, and `OrderCancelledListener` (`@TransactionalEventListener(AFTER_COMMIT)`)
  sends `OrderCancelled` to Kafka only once the cancel is saved. A cancel that fails or rolls
  back notifies nobody.

The event goes to `order-cancelled` (configurable via `ORDER_CANCELLED_TOPIC`), keyed by order
id:

```json
{"eventId":"…uuid…","eventType":"OrderCancelled","eventVersion":1,
 "occurredAt":"2026-12-09T10:15:30Z","orderId":42,"username":"alice",
 "reason":"OUT_OF_STOCK"}
```

`occurredAt` is the stored `cancelledAt`, so the event and the audit record agree. `reason`
is always present and is one of the three codes. A new code may be added later without bumping
`eventVersion`, so consumers should treat an unknown code like `CUSTOMER_REQUEST`.
`eventVersion` is the schema version of this payload. Adding an optional field keeps it at `1`;
removing, renaming or retyping one is breaking and means `2`. `OrderCancelledEventPayloadTest`
pins these exact fields, so a contract change can't slip through unnoticed.

Restoring stock on cancel is pending the product owner's confirmation; it wasn't in the ticket.

---

## Error handling

`GlobalExceptionHandler` is a `@RestControllerAdvice` extending `ResponseEntityExceptionHandler`,
so Spring's own errors (unknown URL, wrong method, unparseable JSON) also come back as
**RFC 9457 `ProblemDetail`** rather than falling into the catch-all.

| Status | Trigger | Body detail |
|---|---|---|
| `400` | `@Valid` failure | adds an `errors` map of field → message |
| `400` | unknown enum value in the body (e.g. a cancel `reason`) | names the bad value and lists the accepted ones |
| `404` | `ProductNotFoundException` | "Product {id} not found" |
| `404` | `OrderNotFoundException` | "Order {id} not found". Also used for someone else's order |
| `409` | `OrderNotCancellableException` | already cancelled, shipped/delivered, or lost a concurrent cancel |
| `409` | `UsernameAlreadyExistsException` | "Username '…' is already taken" |
| `409` | `InsufficientStockException` | requested vs. available |
| `409` | `DataIntegrityViolationException` | generic text; real SQL cause goes to logs only |
| `409` | `OptimisticLockingFailureException` | "This item was just updated by another order." |
| `503` | `InventoryUnavailableException` | "Stock check is temporarily unavailable." |
| `500` | anything else | generic text; full stack trace logged, nothing leaked |

---

## Logging

Logs are **Elastic Common Schema 8.11 JSON on stdout**, produced by Boot's built-in
structured logging — no `logstash-logback-encoder` dependency. Appenders live in
`src/main/resources/logback-spring.xml`.

```json
{"@timestamp":"2026-12-06T03:57:25.488Z","log":{"level":"INFO","logger":"com.shopflow.config.RequestCorrelationFilter"},
 "process":{"pid":23468,"thread":{"name":"main"}},
 "service":{"name":"shopflow-demo","version":"unknown","environment":"local","node":{"name":"unknown"}},
 "message":"POST /orders -> 409 in 37ms","user":{"name":"alice"},
 "trace":{"id":"4f1c2e8a9b7d4e6f8a1c3b5d7e9f0a2c"},"url":{"path":"/orders"},
 "http":{"request":{"method":"POST"},"response":{"status_code":409}},
 "shopflow":{"duration_ms":37},"ecs":{"version":"8.11"}}
```

**JSON is the default.** A container has to emit machine-readable logs without anyone
remembering to set a flag, and the deploy pipeline sets no profile. For a readable terminal
during development, opt out:

```bash
SPRING_PROFILES_ACTIVE=local ./mvnw spring-boot:run
# 2026-12-05T22:57:42.248-05:00  INFO 20884 --- [shopflow-demo] [main] c.s.config.RequestCorrelationFilter : POST /orders -> 409 in 37ms
```

### Correlation

`RequestCorrelationFilter` runs at `HIGHEST_PRECEDENCE`, outside Spring Security's chain
(order −100), so even a request rejected by authentication gets a trace id. It puts
`trace.id`, `http.request.method` and `url.path` into the MDC; `JwtAuthFilter` adds
`user.name` once the caller is known. Every line logged while handling the request carries
all of them.

The MDC keys are dotted ECS field names on purpose — the ECS formatter nests dotted keys, so
`trace.id` is emitted as `{"trace":{"id":"…"}}`, a real ECS field rather than an ad-hoc flat
one. `MDC.clear()` runs in a `finally` block because servlet threads are pooled and a leaked
trace id would be attributed to the next caller.

A caller may supply `X-Request-Id` to continue a trace across services. It is accepted only
if it matches `[A-Za-z0-9._-]{1,64}` and otherwise replaced — the value is echoed back in a
response header and written into every log line, so an unvalidated one invites header
injection. The id is always echoed as `X-Request-Id` so a client can quote it in a bug report.

### Rules this setup depends on

- **Never `System.out`.** A raw text line in the middle of a JSON stream is an unparseable
  record to every log shipper. That is also why `spring.jpa.show-sql` is set to `false`:
  Hibernate's `show-sql` writes to `System.out` directly, bypassing Logback. Use
  `logging.level.org.hibernate.SQL=DEBUG` instead (commented out in `application.properties`).
- **The file must stay named `logback-spring.xml`.** `StructuredLogEncoder` reads the Spring
  `Environment` from the Logback context, which only Boot's `-spring` variant populates.
  Renaming it to `logback.xml` fails startup with *"Unable to find Spring Environment in
  logger context"*.
- **stdout only, no file appender** — 12-factor, and in Kubernetes the kubelet owns rotation.
- Stack traces are serialised into the `error.stack_trace` *field*, so a multi-line exception
  stays one log record.
- Never log the token. `JwtAuthFilter` logs that a token was rejected, never its contents.

## Configuration

`src/main/resources/application.properties` is committed with **env placeholders only**.
No secret is ever in the repo.

| Variable | Default | Notes |
|---|---|---|
| `DB_URL` | `jdbc:postgresql://localhost:5432/shopflow` | |
| `DB_USERNAME` | `postgres` | |
| `DB_PASSWORD` | *(required)* | no default |
| `JWT_SECRET` | *(required)* | **Base64-encoded, ≥ 32 bytes** for HS256 |
| `KAFKA_SERVERS` | `localhost:9092` | |
| `INVENTORY_URL` | `http://localhost:8081` | the `inventory-service` base URL |
| `ORDER_CANCELLED_TOPIC` | `order-cancelled` | Kafka topic for `OrderCancelled`; provisional name |
| `DEPLOY_ENV` | `local` | ECS `service.environment` |
| `APP_VERSION` | `unknown` | ECS `service.version`; set it to the image tag in the deploy |
| `HOSTNAME` | `unknown` | ECS `service.node.name`; Kubernetes sets it to the pod name |
| `SPRING_PROFILES_ACTIVE` | *(none)* | set to `local` or `dev` for plain-text logs |

```bash
# generate a valid JWT_SECRET
openssl rand -base64 32
```

Schema is managed by `spring.jpa.hibernate.ddl-auto=update` — fine for a demo, but see
*Known gaps* below.

---

## Running locally

**Prerequisites:** JDK 17+, a PostgreSQL database named `shopflow`, and (optionally) Kafka on
`localhost:9092` plus something serving `GET /stock/{id}` → `{"inStock": n}` on port 8081.

```bash
export DB_PASSWORD=postgres
export JWT_SECRET=$(openssl rand -base64 32)

./mvnw spring-boot:run          # http://localhost:8080
./mvnw test
```

CORS is pre-configured for a Vite frontend on `http://localhost:5173` and `:5174`.

### Creating an admin

`UserService.registerUser()` hard-codes the role `"Customer"`, and `JwtAuthFilter` maps a role
to the authority `"ROLE_" + role`. Since `SecurityConfig` checks `hasRole("ADMIN")` (i.e.
`ROLE_ADMIN`), an admin cannot be created through the API — promote one directly in the
database, and mind the casing:

```sql
UPDATE users SET role = 'ADMIN' WHERE username = 'alice';
```

### Docker

```bash
docker build -t shopflow .
docker run -p 8080:8080 \
  -e DB_URL=jdbc:postgresql://host.docker.internal:5432/shopflow \
  -e DB_PASSWORD=postgres \
  -e JWT_SECRET=$(openssl rand -base64 32) \
  shopflow
```

The image is a two-stage build: a JDK stage that warms the Maven dependency cache before
copying sources (so code changes don't re-download the world), and a JRE runtime stage that
runs as a non-root user (uid 1001).

---

## Deployment

`.github/workflows/deploy.yml` runs on every push to `main`:

1. Assume an AWS role via **OIDC** — no long-lived keys in GitHub secrets.
2. Build and push the image to ECR, tagged with both the commit SHA and `latest`.
3. `aws ssm send-command` to an EC2 instance running **k3s**:
   `kubectl set image deployment/shopflow` + `kubectl rollout status --timeout=90s`.
4. Assert the SSM invocation status was `Success`, so a failed rollout fails the build.

### Observability

Actuator exposes only `health`, `info`, and `prometheus`. Every metric is tagged with
`application=shopflow-demo`, and `http.server.requests` publishes a percentile histogram so
latency quantiles can be computed server-side in Prometheus.

---

## Known gaps

Honest list of what a reviewer would flag:

- **Kubernetes manifests are not in this repo.** The pipeline patches
  `deployment/shopflow` on the k3s node, but the manifest that created it lives only on that
  box. Losing the instance means rebuilding the deployment by hand.
- **Test coverage is thin.** `RequestCorrelationFilterTest` and `JsonLoggingTest` cover the
  logging setup, but the interesting domain behaviour — stock decrement, version conflict,
  order-visibility rules, circuit-breaker fallback — is not covered. `contextLoads()` needs a
  reachable PostgreSQL and fails without one; CI builds with `-DskipTests`, so that failure
  is currently invisible.
- **Spring Security's authentication machinery is unused.** `AuthController.login()` compares
  the password by hand instead of going through `AuthenticationManager`, which leaves
  `CustomUserDetailsService` as dead code. A consequence: roles come from the token claim, so a
  role change in the database takes effect only when the token expires (≤ 1 hour).
- **Invalid tokens are silently ignored.** `JwtService.isTokenValid()` swallows every exception,
  so a forged or expired token is indistinguishable from no token at all — the caller gets a
  bare `401`/`403` with no `WWW-Authenticate` hint.
- **Triple parsing.** `isTokenValid`, `extractUsername`, and `extractRole` each run a full
  signature verification; one parse returning `Claims` would do.
- **Role casing is inconsistent** — `"Customer"` vs `"ADMIN"` (see *Creating an admin*).
- **The `OrderPlaced` event is published before the transaction commits.** `createOrder` calls
  `orderEventPublisher.orderPlaced(saved)` while still inside `@Transactional`, so the send is
  enqueued before the commit. If the commit then fails, an event announces an order that does
  not exist; if the send fails, the callback only logs it and the order commits anyway, so the
  event is lost. The event is currently at-most-once *and* possibly-phantom. The cheap fix is a
  `@TransactionalEventListener(phase = AFTER_COMMIT)`, which removes phantom events; the proper
  one is a transactional outbox. Consumers should be idempotent regardless, since Kafka is
  at-least-once.
- **`OrderCancelled` is at-most-once.** It is already sent after commit, so it is never
  phantom. But a broker failure after the commit loses it, with only a log line, and the
  customer gets no notification. The cancellation itself is safe in `cancelled_at`/`cancel_reason`,
  so a lost event can be found and re-sent, but nothing does that automatically. An outbox
  would close this too.
- **MDC does not reach other threads.** `OrderEventPublisher`'s Kafka callback runs on a
  producer thread, so its success/failure lines carry no `trace.id` — exactly the lines you
  would want to correlate. Fix is to capture `MDC.getCopyOfContextMap()` before `send()` and
  restore it inside `whenComplete`.
- **The access-log status can be wrong** for an exception that escapes the whole filter chain,
  because the container sets the status after the filter's `finally` block has already read it.
  Anything handled by `GlobalExceptionHandler` — i.e. everything in practice — is accurate.
- **`JwtAuthFilter` is registered twice.** As a `@Component` that is also a `Filter`, Boot
  registers it with the servlet container *and* `SecurityConfig` adds it to the security
  chain. `OncePerRequestFilter` stops it running twice per request, but it also runs for paths
  the security chain would not match. Registering it with a disabled
  `FilterRegistrationBean` is the usual fix.
- **A missing `role` claim yields the authority `ROLE_null`** rather than a rejection.
- **No refresh tokens and no revocation** — a token is valid for its full hour.
- **`ddl-auto=update`** should become a real migration tool (Flyway/Liquibase) before this sees
  production data.
- **Minor:** `spring-boot-starter-actuator` is declared twice in `pom.xml`; actuator settings are
  duplicated across `application.properties` and `application.yml`; `pom.xml` targets Java 17
  while the Dockerfile builds on 21; `InventoryClient` still uses `SimpleClientHttpRequestFactory`,
  which opens a fresh connection per call.
