-- Double-entry ledger.
--
-- Amounts are BIGINT whole rupiah (never float). Each entry carries a SIGNED amount: the change
-- it makes to its account's balance. Every journal's entries sum to exactly 0, so money only
-- moves between accounts and the sum of all balances is always 0.
--
-- The rules below are enforced by the database, not only by the posting service, so a bug in
-- application code (or a hand-written SQL statement) cannot break them:
--   * journals and entries are append-only (no UPDATE / DELETE / TRUNCATE); corrections are new
--     REVERSAL journals;
--   * every journal has at least 2 entries summing to 0 (deferred check at COMMIT);
--   * entries can only be added to a journal created in the same transaction;
--   * ledger_accounts.balance is maintained by a trigger on entry insert and cannot be written
--     directly; it may only go negative for system accounts that allow it.

CREATE TABLE ledger_accounts (
    id             uuid        PRIMARY KEY DEFAULT uuidv7(),
    type           varchar(16) NOT NULL,
    code           varchar(64),
    currency       char(3)     NOT NULL DEFAULT 'IDR',
    balance        bigint      NOT NULL DEFAULT 0,
    allow_negative boolean     NOT NULL DEFAULT false,
    created_at     timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT ledger_accounts_code_key       UNIQUE (code),
    CONSTRAINT ledger_accounts_type_check     CHECK (type IN ('WALLET', 'SYSTEM')),
    -- System accounts are found by code; wallet accounts have none.
    CONSTRAINT ledger_accounts_code_check     CHECK ((type = 'SYSTEM') = (code IS NOT NULL)),
    CONSTRAINT ledger_accounts_currency_check CHECK (currency = 'IDR'),
    CONSTRAINT ledger_accounts_negative_check CHECK (NOT allow_negative OR type = 'SYSTEM'),
    CONSTRAINT ledger_accounts_balance_check  CHECK (allow_negative OR balance >= 0)
);

CREATE TABLE journal_transactions (
    id          uuid         PRIMARY KEY DEFAULT uuidv7(),
    type        varchar(16)  NOT NULL,
    reverses_id uuid         REFERENCES journal_transactions (id),
    description varchar(140) NOT NULL,
    created_at  timestamptz  NOT NULL DEFAULT now(),
    CONSTRAINT journal_transactions_type_check     CHECK (type IN ('TOPUP', 'TRANSFER', 'REVERSAL')),
    CONSTRAINT journal_transactions_reversal_check CHECK ((type = 'REVERSAL') = (reverses_id IS NOT NULL)),
    -- A journal can be reversed at most once.
    CONSTRAINT journal_transactions_reverses_key   UNIQUE (reverses_id)
);

CREATE TABLE ledger_entries (
    id         uuid        PRIMARY KEY DEFAULT uuidv7(),
    journal_id uuid        NOT NULL REFERENCES journal_transactions (id),
    account_id uuid        NOT NULL REFERENCES ledger_accounts (id),
    amount     bigint      NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT ledger_entries_amount_check       CHECK (amount <> 0),
    -- One entry per account per journal (also serves as the index on journal_id).
    CONSTRAINT ledger_entries_journal_account_key UNIQUE (journal_id, account_id)
);

-- Account history, newest first (used by the reconciliation sum and, later, cursor pagination).
CREATE INDEX ledger_entries_account_idx ON ledger_entries (account_id, created_at DESC, id DESC);

-- ---------------------------------------------------------------------------------------------
-- Append-only: journals and entries can never be changed or removed.
-- ---------------------------------------------------------------------------------------------
CREATE FUNCTION ledger_reject_change() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION '% is append-only: % is not allowed (post a reversing journal instead)',
        TG_TABLE_NAME, TG_OP
        USING ERRCODE = 'restrict_violation';
END
$$;

CREATE TRIGGER journal_transactions_append_only
    BEFORE UPDATE OR DELETE ON journal_transactions
    FOR EACH ROW EXECUTE FUNCTION ledger_reject_change();
CREATE TRIGGER journal_transactions_no_truncate
    BEFORE TRUNCATE ON journal_transactions
    FOR EACH STATEMENT EXECUTE FUNCTION ledger_reject_change();

CREATE TRIGGER ledger_entries_append_only
    BEFORE UPDATE OR DELETE ON ledger_entries
    FOR EACH ROW EXECUTE FUNCTION ledger_reject_change();
CREATE TRIGGER ledger_entries_no_truncate
    BEFORE TRUNCATE ON ledger_entries
    FOR EACH STATEMENT EXECUTE FUNCTION ledger_reject_change();

-- ---------------------------------------------------------------------------------------------
-- Timestamps come from the database, never from the client: now() is the transaction start time.
-- ---------------------------------------------------------------------------------------------
CREATE FUNCTION journal_transactions_before_insert() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
    NEW.created_at := now();
    RETURN NEW;
END
$$;

CREATE TRIGGER journal_transactions_before_insert
    BEFORE INSERT ON journal_transactions
    FOR EACH ROW EXECUTE FUNCTION journal_transactions_before_insert();

-- An entry may only join a journal created in the same transaction (same now()); otherwise a
-- balanced pair of entries could be slipped into an old, already committed journal.
CREATE FUNCTION ledger_entries_before_insert() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
    NEW.created_at := now();
    PERFORM 1 FROM journal_transactions WHERE id = NEW.journal_id AND created_at = now();
    IF NOT FOUND THEN
        RAISE EXCEPTION 'ledger entries can only be added to a journal created in the same transaction'
            USING ERRCODE = 'restrict_violation';
    END IF;
    RETURN NEW;
END
$$;

CREATE TRIGGER ledger_entries_before_insert
    BEFORE INSERT ON ledger_entries
    FOR EACH ROW EXECUTE FUNCTION ledger_entries_before_insert();

-- ---------------------------------------------------------------------------------------------
-- Stored balance: changed only by inserting entries, in the same transaction.
-- ---------------------------------------------------------------------------------------------
CREATE FUNCTION ledger_entries_apply_balance() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
    -- Fails with ledger_accounts_balance_check if a non-negative account would go below 0.
    UPDATE ledger_accounts SET balance = balance + NEW.amount WHERE id = NEW.account_id;
    RETURN NULL;
END
$$;

CREATE TRIGGER ledger_entries_apply_balance
    AFTER INSERT ON ledger_entries
    FOR EACH ROW EXECUTE FUNCTION ledger_entries_apply_balance();

CREATE FUNCTION ledger_accounts_guard() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP = 'INSERT' THEN
        IF NEW.balance <> 0 THEN
            RAISE EXCEPTION 'ledger accounts must be opened with balance 0'
                USING ERRCODE = 'restrict_violation';
        END IF;
        NEW.created_at := now();
        RETURN NEW;
    END IF;

    IF TG_OP <> 'UPDATE' THEN  -- DELETE or TRUNCATE
        RAISE EXCEPTION 'ledger accounts cannot be removed (%)', TG_OP
            USING ERRCODE = 'restrict_violation';
    END IF;

    -- Depth 1 = a direct UPDATE statement; depth 2 = the UPDATE run by ledger_entries_apply_balance.
    IF pg_trigger_depth() < 2 THEN
        RAISE EXCEPTION 'ledger_accounts can only change by posting ledger entries'
            USING ERRCODE = 'restrict_violation';
    END IF;
    IF (NEW.id, NEW.type, NEW.code, NEW.currency, NEW.allow_negative, NEW.created_at)
        IS DISTINCT FROM (OLD.id, OLD.type, OLD.code, OLD.currency, OLD.allow_negative, OLD.created_at) THEN
        RAISE EXCEPTION 'only the balance of a ledger account can change'
            USING ERRCODE = 'restrict_violation';
    END IF;
    RETURN NEW;
END
$$;

CREATE TRIGGER ledger_accounts_guard
    BEFORE INSERT OR UPDATE OR DELETE ON ledger_accounts
    FOR EACH ROW EXECUTE FUNCTION ledger_accounts_guard();
CREATE TRIGGER ledger_accounts_no_truncate
    BEFORE TRUNCATE ON ledger_accounts
    FOR EACH STATEMENT EXECUTE FUNCTION ledger_accounts_guard();

-- ---------------------------------------------------------------------------------------------
-- Every journal sums to 0, checked at COMMIT (deferred), once all its entries are inserted.
-- ---------------------------------------------------------------------------------------------
CREATE FUNCTION ledger_check_journal_balanced() RETURNS trigger
LANGUAGE plpgsql AS $$
DECLARE
    v_journal uuid;
    v_count   bigint;
    v_sum     numeric;
BEGIN
    IF TG_TABLE_NAME = 'ledger_entries' THEN
        v_journal := NEW.journal_id;
    ELSE
        v_journal := NEW.id;
    END IF;

    SELECT count(*), coalesce(sum(amount), 0) INTO v_count, v_sum
    FROM ledger_entries WHERE journal_id = v_journal;

    IF v_count < 2 OR v_sum <> 0 THEN
        RAISE EXCEPTION 'journal % is unbalanced: % entries summing to %', v_journal, v_count, v_sum
            USING ERRCODE = 'check_violation';
    END IF;
    RETURN NULL;
END
$$;

CREATE CONSTRAINT TRIGGER journal_transactions_balanced
    AFTER INSERT ON journal_transactions
    DEFERRABLE INITIALLY DEFERRED
    FOR EACH ROW EXECUTE FUNCTION ledger_check_journal_balanced();
CREATE CONSTRAINT TRIGGER ledger_entries_balanced
    AFTER INSERT ON ledger_entries
    DEFERRABLE INITIALLY DEFERRED
    FOR EACH ROW EXECUTE FUNCTION ledger_check_journal_balanced();

-- ---------------------------------------------------------------------------------------------
-- System accounts (reference data, not demo data).
-- ---------------------------------------------------------------------------------------------
-- Source of every top-up (there is no payment gateway). It goes negative by the total topped up,
-- which keeps the sum of all balances at 0.
INSERT INTO ledger_accounts (type, code, allow_negative) VALUES ('SYSTEM', 'SYS_TOPUP_CLEARING', true);
