-- Transactional outbox for the wallet events (contract: wallet-risk-service docs/events.md, v1).
--
-- Each successful top-up or transfer inserts exactly one row here IN THE SAME TRANSACTION as its
-- journal, so the event and the money movement commit or roll back together: a rolled-back posting
-- leaves no row, and a committed one always has its event. A publisher (a later step) sends the
-- unpublished rows to Kafka and then sets published_at.
--
-- The row is built by SQL from the rows the posting has just written (journal, entries, transfer),
-- never from request data, so the event can't disagree with the ledger and can't carry anything the
-- ledger doesn't hold. Events carry ids, amounts and times only: no names, emails, wallet numbers
-- or transfer notes.
--
-- Reversals emit no event in v1: the contract has no event type for them.

CREATE TABLE outbox_events (
    -- The contract's eventId (UUIDv7), the consumers' dedup key.
    event_id       uuid        PRIMARY KEY,
    event_type     varchar(64) NOT NULL,
    schema_version integer     NOT NULL,
    -- The Kafka key: the source wallet (fromWalletId of a transfer, the topped-up wallet).
    wallet_id      uuid        NOT NULL REFERENCES wallets (id),
    -- The full Kafka message value: envelope plus payload, exactly as published.
    value          jsonb       NOT NULL,
    -- The journal's created_at, truncated to the milliseconds the JSON carries.
    occurred_at    timestamptz NOT NULL,
    created_at     timestamptz NOT NULL DEFAULT now(),
    -- Null until the publisher has had the event acknowledged by the broker.
    published_at   timestamptz,
    CONSTRAINT outbox_events_event_id_check       CHECK (uuid_extract_version(event_id) = 7),
    CONSTRAINT outbox_events_event_type_check     CHECK (event_type IN ('TopUpCompleted', 'TransferCompleted')),
    CONSTRAINT outbox_events_schema_version_check CHECK (schema_version >= 1),
    -- The columns repeat envelope fields; they must be the same values, with the contract's JSON
    -- types (eventId and walletId strings, schemaVersion a number, payload an object).
    CONSTRAINT outbox_events_envelope_check CHECK ((
            value -> 'eventId'       = to_jsonb(event_id::text)
        AND value -> 'eventType'     = to_jsonb(event_type)
        AND value -> 'schemaVersion' = to_jsonb(schema_version)
        AND value -> 'walletId'      = to_jsonb(wallet_id::text)
        AND jsonb_typeof(value -> 'payload') = 'object'
    ) IS TRUE)
);

-- The publisher's queue: unpublished rows in event_id order. event_id is a uuidv7() generated
-- when the row is inserted, which is after the posting has locked its ledger accounts. Postings on
-- the same wallet hold the same lock one after the other, so for each wallet (each Kafka key) the
-- event_id order is the order the postings committed. created_at is not used: now() is the start of
-- the transaction, which may come before the wait for the lock.
CREATE INDEX outbox_events_unpublished_idx ON outbox_events (event_id) WHERE published_at IS NULL;

-- ---------------------------------------------------------------------------------------------
-- Rows are never removed or changed, for any role (the owner included). The only change allowed is
-- the publisher marking a row published: published_at set once, from null, nothing else touched.
-- ---------------------------------------------------------------------------------------------
CREATE FUNCTION outbox_events_guard() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP = 'INSERT' THEN
        IF NEW.published_at IS NOT NULL THEN
            RAISE EXCEPTION 'outbox events are inserted unpublished (published_at must be null)'
                USING ERRCODE = 'restrict_violation';
        END IF;
        NEW.created_at := now();
        RETURN NEW;
    END IF;

    IF TG_OP = 'UPDATE' THEN
        IF OLD.published_at IS NULL
            AND NEW.published_at IS NOT NULL
            AND (NEW.event_id, NEW.event_type, NEW.schema_version, NEW.wallet_id, NEW.value,
                 NEW.occurred_at, NEW.created_at)
                IS NOT DISTINCT FROM
                (OLD.event_id, OLD.event_type, OLD.schema_version, OLD.wallet_id, OLD.value,
                 OLD.occurred_at, OLD.created_at) THEN
            RETURN NEW;
        END IF;
        RAISE EXCEPTION 'outbox_events: the only allowed change is setting published_at once, from null'
            USING ERRCODE = 'restrict_violation';
    END IF;

    -- DELETE or TRUNCATE
    RAISE EXCEPTION 'outbox_events rows cannot be removed (%)', TG_OP
        USING ERRCODE = 'restrict_violation';
END
$$;

CREATE TRIGGER outbox_events_guard
    BEFORE INSERT OR UPDATE OR DELETE ON outbox_events
    FOR EACH ROW EXECUTE FUNCTION outbox_events_guard();
CREATE TRIGGER outbox_events_no_truncate
    BEFORE TRUNCATE ON outbox_events
    FOR EACH STATEMENT EXECUTE FUNCTION outbox_events_guard();

-- INSERT only for now: the app writes events but never reads, changes or removes them. The
-- publisher's step adds the SELECT and UPDATE (published_at) it needs.
GRANT INSERT ON outbox_events TO "${app_db_user}";
