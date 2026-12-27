# Tomato Live — System Architecture

## 1. High-Level System Architecture

```mermaid
flowchart LR
    Customer["Customer App / SSE"]
    Restaurant["Restaurant App"]
    Rider["Rider App (5s GPS)"]
    PSP["Payment Gateway"]

    subgraph API["Spring Boot 3 Modular Monolith"]
        Auth["Auth & RBAC (JWT)"]
        Orders["Orders & State Machine"]
        Payments["Webhook Verifier (HMAC)"]
        Riders["Rider Location Service"]
        Dispatch["Dispatch Worker (Async)"]
        Tracking["SSE Registry & ETA"]
        Support["Grounded AI Support"]
    end

    PG[("PostgreSQL 16 (Source of Truth)")]
    Redis[("Redis 7 (GEO, Streams, ZSET, Pub/Sub)")]
    LLM["Optional OpenAI-compatible LLM"]

    Customer -->|POST /api/orders| Orders
    Customer -->|GET /api/orders/:id/track| Tracking
    Customer -->|POST /api/support/ask| Support
    Restaurant -->|POST /api/orders/:id/status| Orders
    Rider -->|POST /api/riders/:id/location| Riders
    Rider -->|POST /offers/:offerId/accept| Dispatch
    PSP -->|POST /api/payments/webhook| Payments

    Orders --> PG
    Payments --> PG
    Riders --> PG
    Riders -->|GEOADD / ZADD| Redis
    Orders -->|AFTER_COMMIT XADD| Redis
    Redis -->|XREADGROUP| Dispatch
    Dispatch -->|Lock Order -> Offer -> Rider| PG
    Tracking -->|PUBLISH / PSUBSCRIBE| Redis
    Support --> PG
    Support -.->|Optional, temp=0.0| LLM
```

---

## 2. Database Schema & Invariants

All schema changes are managed exclusively by Flyway (`src/main/resources/db/migration/V1__init_schema.sql`), with Hibernate running `ddl-auto: validate` in production.

```mermaid
erDiagram
    users ||--o{ restaurants : owns
    users ||--o| riders : profile
    users ||--o{ orders : places
    restaurants ||--o{ orders : receives
    riders ||--o{ orders : delivers
    orders ||--o{ order_status_history : logs
    orders ||--o{ payments : has
    orders ||--o{ payment_webhook_events : triggers
    orders ||--o{ dispatch_offers : offered_for
    riders ||--o{ dispatch_offers : offered_to
    orders ||--o{ support_interactions : discussed_in

    riders {
        uuid id PK
        varchar status "ONLINE|OFFLINE|BUSY"
        int max_capacity "CHECK > 0"
        int active_order_count "CHECK 0..max_capacity"
        double current_lat
        double current_lng
        timestamptz last_location_at
        bigint version
    }

    orders {
        uuid id PK
        varchar idempotency_key UK
        varchar status
        varchar payment_status
        uuid assigned_rider_id FK
        int eta_seconds
        bigint version
    }

    dispatch_offers {
        uuid id PK
        uuid order_id FK
        uuid rider_id FK
        varchar status "PENDING|ACCEPTED|EXPIRED|REJECTED|SUPERSEDED"
        int attempt_number
        timestamptz expires_at
        bigint version
    }
```

### Hard Database Guarantees
- `riders`: `CONSTRAINT chk_rider_capacity CHECK (active_order_count >= 0 AND active_order_count <= max_capacity)`
- `orders`: `UNIQUE (idempotency_key)` prevents duplicate order creation on concurrent retries.
- `payment_webhook_events`: `UNIQUE (event_id)` guarantees idempotent webhook processing.
- `dispatch_offers`:
  - `UNIQUE INDEX uq_dispatch_offers_one_accepted_per_order ON dispatch_offers (order_id) WHERE status = 'ACCEPTED'`
  - `UNIQUE INDEX uq_dispatch_offers_one_pending_per_order ON dispatch_offers (order_id) WHERE status = 'PENDING'`
  - Even if application logic ever had a race bug, PostgreSQL physically refuses two pending or two accepted offers for the same order.

---

## 3. Order State Machine

```mermaid
stateDiagram-v2
    [*] --> PLACED : POST /api/orders
    PLACED --> ACCEPTED : payment_status == SUCCEEDED (Restaurant/Admin)
    ACCEPTED --> READY : Restaurant/Admin (triggers async dispatch)
    READY --> PICKED_UP : Assigned Rider/Admin
    PICKED_UP --> DELIVERED : Assigned Rider/Admin (releases rider capacity)

    PLACED --> CANCELLED : Customer / Restaurant / Admin
    ACCEPTED --> CANCELLED : Customer / Restaurant / Admin
    READY --> CANCELLED : Restaurant / Admin (releases rider capacity)
```

Illegal transitions return `409 INVALID_STATE_TRANSITION`. Accepting before payment succeeds returns `409 PAYMENT_REQUIRED`.

---

## 4. Redis Data Structure Design

| Key Pattern | Redis Type | Purpose | Complexity |
| --- | --- | --- | --- |
| `riders:geo` | GEO (Sorted Set) | Rider `(lng, lat)` spatial index for nearest-rider search | `O(log N + M)` |
| `riders:last_seen` | Sorted Set (score: epoch sec) | Detect riders silent >60s and mark `OFFLINE` | `O(log N + K)` |
| `dispatch:jobs` | Stream + Consumer Group (`dispatch-workers`) | Durable async dispatch queue across replicas | `O(1)` enqueue/ack |
| `dispatch:offer_expirations` | Sorted Set (score: epoch ms) | Prompt 30s offer timeout detection | `O(log N + K)` |
| `tracking:events:{orderId}` | Pub/Sub Channel | Fan out SSE location & status events across replicas | `O(N)` subscribers |

> **Gotcha to remember in interviews**: Redis GEO expects `Point(longitude, latitude)` (`x = lng`, `y = lat`) — swapping them puts riders in the wrong part of the world.

---

## 5. Asynchronous Dispatch Workflow & Concurrency Control

1. Restaurant/Admin transitions an order to `READY`.
2. PostgreSQL commits the transition.
3. `DispatchReadyEventListener` (`@TransactionalEventListener(AFTER_COMMIT)`) pushes `{orderId, attemptNumber, enqueuedAt}` to Redis Stream `dispatch:jobs`. The HTTP request returns immediately without running dispatch.
4. `DispatchWorker` reads messages using `XREADGROUP` (`dispatch-workers`), processes them via `DispatchService.dispatchOrder`, and calls `XACK`.
5. `dispatchOrder` acquires a `PESSIMISTIC_WRITE` lock on `Order`, skips if already assigned or an unexpired `PENDING` offer exists, searches Redis GEO for the closest eligible rider (`ONLINE`, fresh ≤60s, `active_order_count < max_capacity`, not excluded in this round), creates a 30s `PENDING` offer, and registers its deadline in `dispatch:offer_expirations`.
6. When an offer expires, `expireDueOffers()` marks it `EXPIRED` and re-enqueues the order so the next closest rider receives an offer. A periodic DB reconciliation query acts as a recovery safety net if Redis restarts.

### Strict Lock Ordering (Deadlock Prevention)
Every dispatch/accept transaction acquires row locks in the **exact same order**:
1. `Order` (`SELECT ... FOR UPDATE`)
2. `DispatchOffer` (`SELECT ... FOR UPDATE`)
3. `Rider` (`SELECT ... FOR UPDATE` + `entityManager.refresh(rider, PESSIMISTIC_WRITE)` to bypass Hibernate L1 cache staleness)

### Late Acceptance Safety
If a rider hits `POST /api/riders/{id}/offers/{offerId}/accept` after `expiresAt` (checked strictly against server `Instant.now()`), `acceptOffer` **commits** `status = EXPIRED`, re-enqueues the order for reassignment, and *then* throws `410 Gone (OFFER_EXPIRED)` — never rolling back the expiry!

---

## 6. Real-Time Tracking (SSE) & Haversine ETA

- Clients connect to `GET /api/orders/{id}/track` (`text/event-stream`, `X-Accel-Buffering: no`, auth via `Authorization` header or `?token=` for `EventSource`).
- On connect, the server validates ownership and immediately emits a `snapshot` event computed from real PostgreSQL data.
- On every committed `OrderStatusChangedEvent`, `OrderAssignedEvent`, or `RiderLocationUpdatedEvent`:
  - `EtaCalculator` computes Haversine great-circle distance (2 legs before pickup: `rider → restaurant → customer`; 1 leg after `PICKED_UP`: `rider → customer`; `0` when `DELIVERED`; `null` when GPS is missing).
  - Persists `orders.eta_seconds`.
  - Publishes to Redis Pub/Sub `tracking:events:{orderId}` so **every** app instance pushes the event to connected SSE emitters without sticky sessions.

---

## 7. Payment Webhook Security

`POST /api/payments/webhook` reads raw `byte[]` *before* JSON parsing and executes checks in strict order:
1. Parse `X-Signature: t={unix_seconds},v1={hex_signature}`.
2. Reject timestamps outside `±300s` (`401 INVALID_WEBHOOK_TIMESTAMP`) to stop replay attacks.
3. Compute `HMAC-SHA256(secret, "{t}.{rawBody}")` over exact bytes and compare via `MessageDigest.isEqual` (constant-time).
4. Validate event type allowlist (`payment.succeeded`, `payment.failed`, etc.) and `amount_cents` against `order.totalAmountCents`.
5. Deduplicate by `event_id` in `payment_webhook_events` (`UNIQUE(event_id)`). Duplicates return `200 OK` with `idempotent_replay: true`.
6. Never downgrade an already-`SUCCEEDED` payment on an out-of-order failure webhook.

---

## 8. Grounded AI Customer Support

- `OrderSupportTools` runs *first* — enforcing authorization and assembling an immutable `OrderFactsSnapshot` from PostgreSQL + `EtaCalculator`.
- `DelayClassifier` deterministically classifies delays for ops (`PAYMENT_PENDING`, `PAYMENT_FAILED`, `RESTAURANT_PREP_DELAY`, `DISPATCH_SEARCH_DELAY`, `TRANSIT_DELAY`, `CANCELLED`, `NO_DELAY`).
- `SupportAnswerGenerator` calls an optional OpenAI-compatible LLM with `temperature: 0.0` restricted solely to the facts JSON, or uses a deterministic grounded template if unset/unreachable. Missing coordinates/ETAs are explicitly reported as unavailable.
- Every interaction is persisted in `support_interactions` with its `ground_truth_snapshot`.

---

## 9. 20-Minute Technical Walkthrough Cheat Sheet

- **Prevent double assignment**: Redis Consumer Group + `Order → Offer → Rider` row locks + PostgreSQL partial unique indexes.
- **Enforce capacity**: Check under `PESSIMISTIC_WRITE` + `entityManager.refresh` + conditional SQL update + DB `CHECK` constraint.
- **Handle late accepts**: Server-clock check commits `EXPIRED` + re-enqueues before returning `410 Gone`.
- **Scale SSE**: Redis Pub/Sub fans out events to all instances holding open `SseEmitter`s.
- **Prevent webhook forgery/replay**: Raw body HMAC `{t}.{rawBody}` + constant-time compare + timestamp window + `UNIQUE(event_id)`.
- **Prevent AI hallucinations**: Tool-fetched JSON fact sheet passed read-only + deterministic delay classifier + explicit "unavailable" reporting.
