CREATE TABLE IF NOT EXISTS users (
    id UUID PRIMARY KEY,
    email VARCHAR(254) NOT NULL UNIQUE,
    password_hash VARCHAR(60) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE IF NOT EXISTS refresh_sessions (
    user_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    id UUID NOT NULL,
    token_id UUID NOT NULL,
    expires_at TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (user_id, id)
);

CREATE TABLE IF NOT EXISTS receipt_uploads (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    original_filename TEXT NOT NULL,
    media_type TEXT NOT NULL,
    storage_key TEXT,
    status VARCHAR(24) NOT NULL DEFAULT 'PENDING',
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE (user_id, id)
);

CREATE TABLE IF NOT EXISTS transactions (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    transaction_date DATE NOT NULL,
    merchant TEXT NOT NULL,
    normalized_merchant TEXT NOT NULL,
    amount NUMERIC(14, 2) NOT NULL CHECK (amount > 0),
    tax NUMERIC(14, 2) CHECK (tax >= 0),
    direction VARCHAR(7) NOT NULL CHECK (direction IN ('INCOME', 'EXPENSE')),
    category VARCHAR(100),
    note TEXT,
    payment_mode VARCHAR(50),
    source VARCHAR(24) NOT NULL DEFAULT 'MANUAL',
    receipt_upload_id UUID,
    dedup_hash VARCHAR(64) NOT NULL CHECK (dedup_hash ~ '^[0-9a-f]{64}$'),
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE (user_id, dedup_hash),
    UNIQUE (user_id, id),
    FOREIGN KEY (user_id, receipt_upload_id) REFERENCES receipt_uploads(user_id, id)
);

CREATE INDEX IF NOT EXISTS transactions_user_date_idx
    ON transactions (user_id, transaction_date DESC);

ALTER TABLE transactions ADD COLUMN IF NOT EXISTS predicted_category VARCHAR(100);

CREATE TABLE IF NOT EXISTS transaction_items (
    id BIGSERIAL PRIMARY KEY,
    transaction_id UUID NOT NULL REFERENCES transactions(id) ON DELETE CASCADE,
    user_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    item_name VARCHAR(255) NOT NULL,
    quantity DECIMAL(10, 2) DEFAULT 1 CHECK (quantity > 0),
    unit_price DECIMAL(10, 2) CHECK (unit_price >= 0),
    total_price DECIMAL(10, 2) NOT NULL CHECK (total_price > 0),
    category VARCHAR(100),
    ocr_confidence DECIMAL(5, 2) CHECK (ocr_confidence BETWEEN 0 AND 1)
);

CREATE INDEX IF NOT EXISTS transaction_items_user_txn_idx
    ON transaction_items (user_id, transaction_id);

CREATE INDEX IF NOT EXISTS transaction_items_user_name_idx
    ON transaction_items (user_id, lower(item_name));

CREATE TABLE IF NOT EXISTS subscriptions (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    merchant TEXT NOT NULL,
    normalized_merchant TEXT NOT NULL,
    kind VARCHAR(16) NOT NULL CHECK (kind IN ('FIXED', 'HABITUAL')),
    interval_days INTEGER NOT NULL CHECK (interval_days > 0),
    last_payment_amount NUMERIC(14, 2) NOT NULL CHECK (last_payment_amount > 0),
    next_renewal_date DATE NOT NULL,
    annualized_cost NUMERIC(14, 2) NOT NULL CHECK (annualized_cost >= 0),
    price_hike BOOLEAN NOT NULL DEFAULT FALSE,
    active BOOLEAN NOT NULL DEFAULT TRUE,
    UNIQUE (user_id, normalized_merchant, kind)
);

CREATE INDEX IF NOT EXISTS subscriptions_user_renewal_idx
    ON subscriptions (user_id, next_renewal_date) WHERE active;

ALTER TABLE subscriptions ADD COLUMN IF NOT EXISTS cadence VARCHAR(12);
ALTER TABLE subscriptions ADD COLUMN IF NOT EXISTS last_payment_date DATE;
ALTER TABLE subscriptions ADD COLUMN IF NOT EXISTS projected_amount NUMERIC(22, 2);
ALTER TABLE subscriptions ADD COLUMN IF NOT EXISTS active_through DATE;
ALTER TABLE subscriptions ADD COLUMN IF NOT EXISTS observed_payments INTEGER;
ALTER TABLE subscriptions ADD COLUMN IF NOT EXISTS previous_price NUMERIC(22, 2);
ALTER TABLE subscriptions ADD COLUMN IF NOT EXISTS price_hike_date DATE;
ALTER TABLE subscriptions ALTER COLUMN last_payment_amount TYPE NUMERIC(22, 2);
ALTER TABLE subscriptions ALTER COLUMN annualized_cost TYPE NUMERIC(22, 2);

CREATE TABLE IF NOT EXISTS subscription_scans (
    user_id UUID PRIMARY KEY REFERENCES users(id) ON DELETE CASCADE,
    data_through DATE NOT NULL,
    source_digest VARCHAR(64) NOT NULL,
    analyzed_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE IF NOT EXISTS merchant_rules (
    user_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    normalized_merchant TEXT NOT NULL,
    category VARCHAR(100) NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (user_id, normalized_merchant)
);

-- Store aliases confirmed during bill review: normalized_merchant is the
-- detected header, canonical_merchant is the user's corrected store name.
-- Alias rows keep category = '' so category-rule lookups ignore them.
ALTER TABLE merchant_rules ADD COLUMN IF NOT EXISTS canonical_merchant VARCHAR(200);

CREATE TABLE IF NOT EXISTS feedback_logs (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    transaction_id UUID,
    raw_text TEXT NOT NULL,
    predicted_category VARCHAR(100),
    final_category VARCHAR(100) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    FOREIGN KEY (user_id, transaction_id) REFERENCES transactions(user_id, id)
);

CREATE INDEX IF NOT EXISTS feedback_logs_user_time_idx
    ON feedback_logs (user_id, created_at DESC);

CREATE TABLE IF NOT EXISTS model_versions (
    user_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    version INTEGER NOT NULL CHECK (version > 0),
    macro_f1 DOUBLE PRECISION NOT NULL CHECK (macro_f1 BETWEEN 0 AND 1),
    correction_count INTEGER NOT NULL DEFAULT 0 CHECK (correction_count >= 0),
    artifact_key TEXT NOT NULL,
    promoted BOOLEAN NOT NULL DEFAULT FALSE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (user_id, version)
);

ALTER TABLE model_versions ADD COLUMN IF NOT EXISTS feedback_revision BIGINT NOT NULL DEFAULT 0;
