-- ============================================================================
-- Tomato Live - V1 Initial PostgreSQL Schema
-- Designed for 50,000+ orders/day with strict concurrency & idempotency guards.
-- ============================================================================

-- 1. Users (Auth & Role Management)
CREATE TABLE users (
    id              UUID PRIMARY KEY,
    email           VARCHAR(255) NOT NULL UNIQUE,
    password_hash   VARCHAR(255) NOT NULL,
    full_name       VARCHAR(255) NOT NULL,
    role            VARCHAR(32)  NOT NULL CHECK (role IN ('CUSTOMER', 'RESTAURANT', 'RIDER', 'ADMIN')),
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_at      TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_users_role ON users (role);

-- 2. Restaurants
CREATE TABLE restaurants (
    id              UUID PRIMARY KEY,
    owner_user_id   UUID         NOT NULL REFERENCES users (id),
    name            VARCHAR(255) NOT NULL,
    address         VARCHAR(500),
    lat             DOUBLE PRECISION NOT NULL CHECK (lat BETWEEN -90 AND 90),
    lng             DOUBLE PRECISION NOT NULL CHECK (lng BETWEEN -180 AND 180),
    is_open         BOOLEAN      NOT NULL DEFAULT TRUE,
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_at      TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_restaurants_owner ON restaurants (owner_user_id);

-- 3. Riders (with DB-enforced capacity invariants)
CREATE TABLE riders (
    id                  UUID PRIMARY KEY,
    user_id             UUID         NOT NULL UNIQUE REFERENCES users (id),
    name                VARCHAR(255) NOT NULL,
    status              VARCHAR(32)  NOT NULL DEFAULT 'OFFLINE' CHECK (status IN ('ONLINE', 'OFFLINE', 'BUSY')),
    max_capacity        INT          NOT NULL DEFAULT 2 CHECK (max_capacity > 0),
    active_order_count  INT          NOT NULL DEFAULT 0,
    current_lat         DOUBLE PRECISION CHECK (current_lat IS NULL OR current_lat BETWEEN -90 AND 90),
    current_lng         DOUBLE PRECISION CHECK (current_lng IS NULL OR current_lng BETWEEN -180 AND 180),
    last_location_at    TIMESTAMPTZ,
    version             BIGINT       NOT NULL DEFAULT 0,
    created_at          TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_at          TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    -- Hard database guarantee: a rider can never hold negative or over-capacity orders.
    CONSTRAINT chk_rider_capacity CHECK (active_order_count >= 0 AND active_order_count <= max_capacity)
);

CREATE INDEX idx_riders_status_last_seen ON riders (status, last_location_at);

-- 4. Orders (core lifecycle + idempotency key + optimistic version)
CREATE TABLE orders (
    id                  UUID PRIMARY KEY,
    customer_id         UUID         NOT NULL REFERENCES users (id),
    restaurant_id       UUID         NOT NULL REFERENCES restaurants (id),
    assigned_rider_id   UUID         REFERENCES riders (id),
    idempotency_key     VARCHAR(255) UNIQUE,
    status              VARCHAR(32)  NOT NULL CHECK (status IN ('PLACED', 'ACCEPTED', 'READY', 'PICKED_UP', 'DELIVERED', 'CANCELLED')),
    payment_status      VARCHAR(32)  NOT NULL DEFAULT 'PENDING' CHECK (payment_status IN ('PENDING', 'SUCCEEDED', 'FAILED')),
    delivery_lat        DOUBLE PRECISION NOT NULL CHECK (delivery_lat BETWEEN -90 AND 90),
    delivery_lng        DOUBLE PRECISION NOT NULL CHECK (delivery_lng BETWEEN -180 AND 180),
    delivery_address    VARCHAR(500),
    total_amount_cents  BIGINT       NOT NULL CHECK (total_amount_cents >= 0),
    currency            VARCHAR(8)   NOT NULL DEFAULT 'INR',
    items_json          TEXT         NOT NULL DEFAULT '[]',
    eta_seconds         INT,
    accepted_at         TIMESTAMPTZ,
    ready_at            TIMESTAMPTZ,
    picked_up_at        TIMESTAMPTZ,
    delivered_at        TIMESTAMPTZ,
    cancelled_at        TIMESTAMPTZ,
    cancellation_reason VARCHAR(500),
    version             BIGINT       NOT NULL DEFAULT 0,
    created_at          TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_at          TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_orders_customer ON orders (customer_id, created_at DESC);
CREATE INDEX idx_orders_restaurant_status ON orders (restaurant_id, status);
CREATE INDEX idx_orders_rider_status ON orders (assigned_rider_id, status);
CREATE INDEX idx_orders_ready_unassigned ON orders (status, ready_at)
    WHERE status = 'READY' AND assigned_rider_id IS NULL;

-- 5. Order Status Audit History
CREATE TABLE order_status_history (
    id                  UUID PRIMARY KEY,
    order_id            UUID         NOT NULL REFERENCES orders (id) ON DELETE CASCADE,
    from_status         VARCHAR(32),
    to_status           VARCHAR(32)  NOT NULL,
    changed_by_user_id  UUID         REFERENCES users (id),
    reason              VARCHAR(500),
    created_at          TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_order_history_order ON order_status_history (order_id, created_at);

-- 6. Payments
CREATE TABLE payments (
    id                  UUID PRIMARY KEY,
    order_id            UUID         NOT NULL REFERENCES orders (id),
    provider_payment_id VARCHAR(255) UNIQUE,
    amount_cents        BIGINT       NOT NULL CHECK (amount_cents >= 0),
    currency            VARCHAR(8)   NOT NULL DEFAULT 'INR',
    status              VARCHAR(32)  NOT NULL CHECK (status IN ('PENDING', 'SUCCEEDED', 'FAILED')),
    failure_reason      VARCHAR(500),
    created_at          TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_at          TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_payments_order ON payments (order_id);

-- 7. Payment Webhook Event Ledger (idempotency + replay protection)
CREATE TABLE payment_webhook_events (
    id                  UUID PRIMARY KEY,
    event_id            VARCHAR(255) NOT NULL UNIQUE,
    event_type          VARCHAR(100) NOT NULL,
    order_id            UUID         REFERENCES orders (id),
    signature_timestamp BIGINT       NOT NULL,
    payload_sha256      VARCHAR(64)  NOT NULL,
    processing_status   VARCHAR(32)  NOT NULL,
    processed_at        TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_webhook_events_order ON payment_webhook_events (order_id);

-- 8. Dispatch Offers (core concurrency defense for rider assignment)
CREATE TABLE dispatch_offers (
    id                  UUID PRIMARY KEY,
    order_id            UUID         NOT NULL REFERENCES orders (id),
    rider_id            UUID         NOT NULL REFERENCES riders (id),
    status              VARCHAR(32)  NOT NULL CHECK (status IN ('PENDING', 'ACCEPTED', 'REJECTED', 'EXPIRED', 'SUPERSEDED')),
    distance_meters     DOUBLE PRECISION NOT NULL DEFAULT 0,
    attempt_number      INT          NOT NULL DEFAULT 1,
    offered_at          TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    expires_at          TIMESTAMPTZ  NOT NULL,
    responded_at        TIMESTAMPTZ,
    version             BIGINT       NOT NULL DEFAULT 0,
    CONSTRAINT uq_dispatch_offer_order_rider_attempt UNIQUE (order_id, rider_id, attempt_number)
);

-- CRITICAL INVARIANT #1: At most ONE accepted offer can EVER exist for a given order.
CREATE UNIQUE INDEX uq_dispatch_offers_one_accepted_per_order
    ON dispatch_offers (order_id)
    WHERE status = 'ACCEPTED';

-- CRITICAL INVARIANT #2: At most ONE active pending offer can exist for a given order at a time.
CREATE UNIQUE INDEX uq_dispatch_offers_one_pending_per_order
    ON dispatch_offers (order_id)
    WHERE status = 'PENDING';

CREATE INDEX idx_dispatch_offers_rider_status ON dispatch_offers (rider_id, status, expires_at);
CREATE INDEX idx_dispatch_offers_pending_expiry ON dispatch_offers (expires_at)
    WHERE status = 'PENDING';

-- 9. AI Customer Support Interaction Audit Log
CREATE TABLE support_interactions (
    id                      UUID PRIMARY KEY,
    order_id                UUID         REFERENCES orders (id),
    user_id                 UUID         NOT NULL REFERENCES users (id),
    question                TEXT         NOT NULL,
    answer                  TEXT         NOT NULL,
    delay_category          VARCHAR(64)  NOT NULL,
    ground_truth_snapshot   TEXT         NOT NULL,
    created_at              TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_support_interactions_order ON support_interactions (order_id, created_at DESC);
