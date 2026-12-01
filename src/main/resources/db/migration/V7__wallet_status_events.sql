-- Audit trail of admin freeze/unfreeze actions: who changed a wallet's status, to what, when and
-- why. Written in the same transaction as the status change; append-only like the ledger.

CREATE TABLE wallet_status_events (
    id         uuid         PRIMARY KEY DEFAULT uuidv7(),
    wallet_id  uuid         NOT NULL REFERENCES wallets (id),
    status     varchar(16)  NOT NULL,
    changed_by uuid         NOT NULL REFERENCES users (id),
    reason     varchar(200) NOT NULL,
    created_at timestamptz  NOT NULL DEFAULT now(),
    CONSTRAINT wallet_status_events_status_check CHECK (status IN ('ACTIVE', 'FROZEN')),
    CONSTRAINT wallet_status_events_reason_check CHECK (length(btrim(reason)) > 0)
);

CREATE INDEX wallet_status_events_wallet_idx ON wallet_status_events (wallet_id, created_at);

CREATE TRIGGER wallet_status_events_append_only
    BEFORE UPDATE OR DELETE ON wallet_status_events
    FOR EACH ROW EXECUTE FUNCTION ledger_reject_change();
CREATE TRIGGER wallet_status_events_no_truncate
    BEFORE TRUNCATE ON wallet_status_events
    FOR EACH STATEMENT EXECUTE FUNCTION ledger_reject_change();

GRANT SELECT, INSERT ON wallet_status_events TO "${app_db_user}";
