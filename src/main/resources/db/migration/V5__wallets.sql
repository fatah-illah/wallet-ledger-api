-- Wallets: the product a user sees (number, status), each backed by exactly one WALLET ledger
-- account that holds the money. The ledger never references users; wallets do.

CREATE TABLE wallets (
    id                uuid        PRIMARY KEY DEFAULT uuidv7(),
    owner_id          uuid        NOT NULL REFERENCES users (id),
    -- 1..5: the per-user limit is enforced by the database, not by a count-then-insert in code
    -- (which two concurrent requests could both pass).
    slot              smallint    NOT NULL,
    -- Public number used to receive transfers: 9 random digits + a Luhn check digit.
    wallet_number     char(10)    NOT NULL,
    ledger_account_id uuid        NOT NULL REFERENCES ledger_accounts (id),
    currency          char(3)     NOT NULL DEFAULT 'IDR',
    status            varchar(16) NOT NULL DEFAULT 'ACTIVE',
    created_at        timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT wallets_owner_slot_key        UNIQUE (owner_id, slot),
    CONSTRAINT wallets_wallet_number_key     UNIQUE (wallet_number),
    CONSTRAINT wallets_ledger_account_key    UNIQUE (ledger_account_id),
    CONSTRAINT wallets_slot_check            CHECK (slot BETWEEN 1 AND 5),
    CONSTRAINT wallets_wallet_number_check   CHECK (wallet_number ~ '^[1-9][0-9]{9}$'),
    CONSTRAINT wallets_currency_check        CHECK (currency = 'IDR'),
    CONSTRAINT wallets_status_check          CHECK (status IN ('ACTIVE', 'FROZEN'))
);

-- The app may create and read wallets. Freezing (Step 12) and the transfer-time row lock
-- (Step 10, FOR SHARE needs UPDATE on at least one column) will add UPDATE (status) only.
GRANT SELECT, INSERT ON wallets TO "${app_db_user}";
