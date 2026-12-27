# Tomato Live — Order Dispatch & Live Tracking Backend

Production-quality food delivery order dispatch and live tracking backend built for the **India AI Open Round 2 Software Engineer (Backend)** challenge.

Designed for **50,000+ orders/day** with strict concurrency safety, Redis-backed geospatial tracking and async queues, real-time SSE tracking, HMAC-secured payment webhooks, and database-grounded AI customer support.

---

## Key Features

- **JWT Authentication & RBAC**: Four roles (`CUSTOMER`, `RESTAURANT`, `RIDER`, `ADMIN`), BCrypt password hashing, ownership enforcement, and uniform JSON error responses.
- **Order Lifecycle & State Machine**: Enforces `PLACED → ACCEPTED → READY → PICKED_UP → DELIVERED` with payment gating (`PLACED → ACCEPTED` requires `SUCCEEDED` payment), cancellation rules, full audit history, and race-safe `Idempotency-Key` support.
- **Secure Payment Webhook**: Verifies Stripe-style `X-Signature: t={unix_seconds},v1={hex_signature}` over `{t}.{rawBody}` using HMAC-SHA256 + constant-time comparison, timestamp freshness checks, replay ledger, amount verification, and idempotent processing.
- **Redis GEO Rider Tracking**: Accepts 5-second location updates, indexes riders in `riders:geo`, serves fast radius searches, and automatically marks riders `OFFLINE` after 60 seconds of silence.
- **Asynchronous Dispatch Engine**: Never runs inside HTTP requests. Publishes `READY` orders to **Redis Streams** (`dispatch:jobs`) after DB commit; background consumer-group workers offer the nearest eligible rider a 30-second offer and reassign on expiry. Strict lock ordering (`Order → Offer → Rider`), `EntityManager.refresh`, and PostgreSQL partial unique indexes prevent double assignment and capacity violations.
- **Real-Time Tracking (SSE) & Haversine ETA**: Streams live rider coordinates, order status, and stage-aware ETA via `GET /api/orders/{id}/track`, fanned out horizontally via Redis Pub/Sub.
- **Grounded AI Customer Support**: Answers `"Where is my order?"` and `"Why is my order late?"` using live backend tool calls (`OrderSupportTools`), classifies delays deterministically for ops, optionally calls an OpenAI-compatible LLM (`temperature: 0.0`), and falls back reliably without ever inventing status, GPS, or ETA.
- **Flag-Gated Evaluation Endpoint**: `POST /api/eval/actors` dynamically creates real persisted actors and signed JWTs only when `EVAL_ENABLED=true`.

---

## Technology Stack

- **Language / Framework**: Java 17, Spring Boot 3.2.5
- **Security**: Spring Security, JJWT 0.12.5 (HS256), BCrypt
- **Database**: PostgreSQL 16 (Flyway migrations, Spring Data JPA, Hibernate 6)
- **Caching / Geo / Queues / PubSub**: Redis 7 (Lettuce)
- **Real-Time Streaming**: Server-Sent Events (SSE)
- **API Docs**: Springdoc OpenAPI / Swagger UI at `/docs`
- **Testing**: JUnit 5, Mockito, Spring Boot MockMvc, H2 (test profile only), Python 3 stdlib load simulator
- **Deployment**: Multi-stage Docker + Docker Compose

---

## Quick Start (Docker Compose)

1. Copy `.env.example` to `.env` (never commit `.env`!):
   ```bash
   cp .env.example .env
   ```
2. Update `JWT_SECRET` (at least 32 characters) and `DB_PASSWORD`. Keep `PAYMENT_WEBHOOK_SECRET=whsec_aiopen_r2_test` for Round 2 evaluation.
3. Start PostgreSQL, Redis, and the backend:
   ```bash
   docker compose up --build -d
   ```
4. Verify health and OpenAPI docs:
   - Health check: `http://localhost:8080/actuator/health`
   - Swagger UI: `http://localhost:8080/docs`
   - OpenAPI JSON: `http://localhost:8080/v3/api-docs`

---

## Local Build Without Docker

Requires Java 17, PostgreSQL 16+, and Redis 7+.

```powershell
# Windows
.\mvnw.cmd clean package -DskipTests
java -jar target/tomato-live-1.0.0.jar
```

```bash
# Linux / macOS
./mvnw clean package -DskipTests
java -jar target/tomato-live-1.0.0.jar
```

---

## Environment Variables

| Variable | Required | Default | Description |
| --- | --- | --- | --- |
| `SERVER_PORT` | No | `8080` | HTTP server port |
| `DB_URL` | Yes | `jdbc:postgresql://localhost:5432/tomato_live` | PostgreSQL JDBC URL |
| `DB_USERNAME` | Yes | `tomato` | PostgreSQL user |
| `DB_PASSWORD` | Yes | `tomato_dev_password` | PostgreSQL password |
| `REDIS_HOST` | Yes | `localhost` | Redis host |
| `REDIS_PORT` | Yes | `6379` | Redis port |
| `REDIS_PASSWORD` | No | *(empty)* | Redis password |
| `JWT_SECRET` | Yes | *(change in prod)* | HS256 secret (≥32 bytes) |
| `JWT_EXPIRATION_SECONDS` | No | `86400` | JWT TTL in seconds |
| `PAYMENT_WEBHOOK_SECRET` | Yes | `whsec_aiopen_r2_test` | HMAC-SHA256 webhook secret |
| `PAYMENT_WEBHOOK_TOLERANCE_SECONDS` | No | `300` | Allowed timestamp skew for replay protection |
| `DISPATCH_WORKER_ENABLED` | No | `true` | Enable background Redis Streams dispatch worker |
| `DISPATCH_SEARCH_RADIUS_KM` | No | `10.0` | Radius for nearest-rider GEO search |
| `DISPATCH_OFFER_TTL_SECONDS` | No | `30` | Rider offer expiration time |
| `DISPATCH_MAX_OFFER_ROUNDS` | No | `5` | Max dispatch retry rounds |
| `RIDER_STALE_AFTER_SECONDS` | No | `60` | Auto-offline threshold without GPS updates |
| `RIDER_DEFAULT_AVG_SPEED_KMPH` | No | `25.0` | Average speed for Haversine ETA calculation |
| `EVAL_ENABLED` | No | `false` | Enables `POST /api/eval/actors` (keep `false` in prod) |
| `AI_SUPPORT_API_URL` | No | *(empty)* | Optional OpenAI-compatible chat completions URL |
| `AI_SUPPORT_API_KEY` | No | *(empty)* | Optional LLM API key (uses grounded fallback if unset) |
| `AI_SUPPORT_MODEL` | No | `gpt-4o-mini` | Optional LLM model name |

---

## API Endpoints

### Mandatory Challenge Endpoints
| Method | Path | Auth | Purpose |
| --- | --- | --- | --- |
| `POST` | `/api/orders` | `CUSTOMER` / `ADMIN` | Create order (supports `Idempotency-Key` header) |
| `GET` | `/api/orders/{id}` | Owner / Restaurant / Rider / `ADMIN` | Fetch order details & status history |
| `POST` | `/api/orders/{id}/status` | Role-gated per transition | Advance state machine or cancel |
| `POST` | `/api/riders/{id}/location` | Rider (self) / `ADMIN` | Update GPS location (Redis GEO + heartbeat) |
| `GET` | `/api/riders/{id}/offers` | Rider (self) / `ADMIN` | List dispatch offers (`?status=PENDING` supported) |
| `POST` | `/api/riders/{id}/offers/{offerId}/accept` | Rider (self) / `ADMIN` | Atomically accept offer (locked, expiry & capacity safe) |
| `GET` | `/api/orders/{id}/track` | Owner / Restaurant / Rider / `ADMIN` | SSE live stream (`Authorization` header or `?token=`) |
| `POST` | `/api/payments/webhook` | `X-Signature` HMAC-SHA256 | Process signed payment success/failure events |
| `POST` | `/api/support/ask` | Owner / Restaurant / Rider / `ADMIN` | Grounded AI customer support + delay classification |
| `POST` | `/api/eval/actors` | Flag-gated (`EVAL_ENABLED=true`) | Seed riders, restaurants, customers with real JWTs |

### Supporting Endpoints
- Auth: `POST /api/auth/register`, `POST /api/auth/login`, `GET /api/auth/me`
- Users: `GET /api/users/me`, `GET /api/users/{id}`, `GET /api/users` (`ADMIN`)
- Restaurants: `POST /api/restaurants`, `GET /api/restaurants`, `GET /api/restaurants/{id}`, `PATCH /api/restaurants/{id}`
- Riders: `GET /api/riders/{id}`
- Support Audit: `GET /api/support/orders/{orderId}/interactions`
- Admin: `GET /api/admin/summary`, `GET /api/admin/orders`, `GET /api/admin/riders`, `GET /api/admin/users`
- Ops & Docs: `GET /actuator/health`, `GET /docs`, `GET /v3/api-docs`

---

## Authentication & Webhook Signing

Pass the JWT returned by `/api/auth/login` or `/api/eval/actors`:
```http
Authorization: Bearer <jwt_token>
```
For browser `EventSource` SSE clients that cannot attach custom headers, `/api/orders/{id}/track?token=<jwt_token>` is also supported.

### Signing a Payment Webhook (Python Example)
```python
import hashlib, hmac, json, time

secret = "whsec_aiopen_r2_test"
raw_body = json.dumps({
    "event_id": "evt_1001",
    "event_type": "payment.succeeded",
    "order_id": "<ORDER_UUID>",
    "provider_payment_id": "pay_1001",
    "amount_cents": 25000
}).encode("utf-8")

ts = int(time.time())
sig = hmac.new(secret.encode(), f"{ts}.".encode() + raw_body, hashlib.sha256).hexdigest()
header = f"t={ts},v1={sig}"
```

---

## Testing & Load Simulation

### Automated Test Suite (37 tests)
```powershell
.\mvnw.cmd test
```
Covers repository invariants, JWT/RBAC, order state machine, idempotency, HMAC webhook security, Redis GEO operations, Redis Streams operations, **multi-threaded dispatch & capacity concurrency**, Haversine ETA, SSE tracking authorization, and grounded AI support.

### Python Load & Concurrency Simulator
Against a running backend with `EVAL_ENABLED=true`:
```bash
# Full run (includes 30s+ real offer expiration check)
python scripts/simulate.py --base-url http://localhost:8080

# Quick smoke run
python scripts/simulate.py --base-url http://localhost:8080 --skip-expiry-wait
```
Simulates **200 orders**, **100 riders**, continuous GPS movement, duplicate `Idempotency-Key` replays, forged & duplicate payment webhooks, simultaneous dispatch, offer expiration, concurrent acceptance, and verifies **0 duplicate assignments** and **0 capacity violations**.

---

## Live Deployment & Documentation Links
- **Swagger UI**: `<BASE_URL>/docs`
- **OpenAPI Spec**: `<BASE_URL>/v3/api-docs`
- **Health Check**: `<BASE_URL>/actuator/health`

*(See [ARCHITECTURE.md](ARCHITECTURE.md) for system diagrams, database design, concurrency proofs, and interview walkthrough notes.)*
