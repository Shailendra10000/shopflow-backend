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
│   ├── JwtAuthFilter.java           Bearer header ─▶ SecurityContext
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
| `POST` | `/orders` | authenticated | `201` + `OrderResponseDto` |
| `GET` | `/orders` | `ADMIN` | `200` + all orders |
| `GET` | `/orders/my` | authenticated | `200` + caller's orders |
| `GET` | `/orders/{id}` | authenticated | `200` if owner or admin, else `404` |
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

---

## Error handling

`GlobalExceptionHandler` is a `@RestControllerAdvice` extending `ResponseEntityExceptionHandler`,
so Spring's own errors (unknown URL, wrong method, unparseable JSON) also come back as
**RFC 9457 `ProblemDetail`** rather than falling into the catch-all.

| Status | Trigger | Body detail |
|---|---|---|
| `400` | `@Valid` failure | adds an `errors` map of field → message |
| `404` | `ProductNotFoundException` | "Product {id} not found" |
| `409` | `UsernameAlreadyExistsException` | "Username '…' is already taken" |
| `409` | `InsufficientStockException` | requested vs. available |
| `409` | `DataIntegrityViolationException` | generic text; real SQL cause goes to logs only |
| `409` | `OptimisticLockingFailureException` | "This item was just updated by another order." |
| `503` | `InventoryUnavailableException` | "Stock check is temporarily unavailable." |
| `500` | anything else | generic text; full stack trace logged, nothing leaked |

---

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
- **Test coverage is one `contextLoads()` test.** None of the interesting behaviour — stock
  decrement, version conflict, order-visibility rules, circuit-breaker fallback — is covered.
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
- **Leftover debug output.** `System.out.println("DEBUG ROLE: …")` in `JwtAuthFilter` prints
  every caller's role to stdout; `InventoryClient` also uses `System.out` while the rest of the
  codebase uses SLF4J.
- **No refresh tokens and no revocation** — a token is valid for its full hour.
- **`ddl-auto=update`** should become a real migration tool (Flyway/Liquibase) before this sees
  production data.
- **Minor:** `spring-boot-starter-actuator` is declared twice in `pom.xml`; actuator settings are
  duplicated across `application.properties` and `application.yml`; `pom.xml` targets Java 17
  while the Dockerfile builds on 21.
