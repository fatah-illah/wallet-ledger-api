-- Idempotency keys for money endpoints (top-up, transfer). A row is inserted in the SAME
-- transaction as the money movement it describes, so either both exist or neither does: a retried
-- request can never move money twice. Only successful results are stored; a failed request rolls
-- back and leaves no row, so it may be retried with the same key.

CREATE TABLE idempotency_keys (
    user_id         uuid         NOT NULL REFERENCES users (id),
    idempotency_key varchar(255) NOT NULL,
    -- SHA-256 (hex) of method, path and canonical request body: same key + different request = 422.
    request_hash    char(64)     NOT NULL,
    response_status smallint     NOT NULL,
    response_body   text         NOT NULL,
    created_at      timestamptz  NOT NULL DEFAULT now(),
    expires_at      timestamptz  NOT NULL,
    -- Keys are scoped per user; also the last-resort guard if two requests ever got past the lock.
    CONSTRAINT idempotency_keys_pkey         PRIMARY KEY (user_id, idempotency_key),
    CONSTRAINT idempotency_keys_expiry_check CHECK (expires_at > created_at)
);

-- For the periodic purge of expired keys.
CREATE INDEX idempotency_keys_expires_idx ON idempotency_keys (expires_at);

-- DELETE (not UPDATE) so expired keys can be purged and a key reused after it expires. This is not
-- a ledger table; the ledger stays SELECT/INSERT only.
GRANT SELECT, INSERT, DELETE ON idempotency_keys TO "${app_db_user}";
