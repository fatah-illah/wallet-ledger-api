-- Transfers between wallets. Each row describes one TRANSFER journal; its id IS the journal id,
-- so a transfer and its ledger entries are found by the same id. The money itself lives only in
-- the ledger; this table adds who sent what to whom, and the note.

CREATE TABLE transfers (
    id             uuid         PRIMARY KEY REFERENCES journal_transactions (id),
    from_wallet_id uuid         NOT NULL REFERENCES wallets (id),
    to_wallet_id   uuid         NOT NULL REFERENCES wallets (id),
    amount         bigint       NOT NULL,
    note           varchar(140),
    created_at     timestamptz  NOT NULL DEFAULT now(),
    CONSTRAINT transfers_amount_check           CHECK (amount > 0),
    CONSTRAINT transfers_distinct_wallets_check CHECK (from_wallet_id <> to_wallet_id)
);

-- "Transfers involving this wallet" (visibility check, later history).
CREATE INDEX transfers_from_wallet_idx ON transfers (from_wallet_id);
CREATE INDEX transfers_to_wallet_idx   ON transfers (to_wallet_id);

-- Append-only, like the journals it describes.
CREATE TRIGGER transfers_append_only
    BEFORE UPDATE OR DELETE ON transfers
    FOR EACH ROW EXECUTE FUNCTION ledger_reject_change();
CREATE TRIGGER transfers_no_truncate
    BEFORE TRUNCATE ON transfers
    FOR EACH STATEMENT EXECUTE FUNCTION ledger_reject_change();

GRANT SELECT, INSERT ON transfers TO "${app_db_user}";

-- The app's only UPDATE privilege, and only on one column. It is needed to (a) lock the two wallet
-- rows of a transfer with SELECT ... FOR SHARE, which requires UPDATE on at least one column, and
-- (b) freeze/unfreeze wallets in Step 12.
GRANT UPDATE (status) ON wallets TO "${app_db_user}";
