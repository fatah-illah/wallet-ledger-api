-- Baseline: the schema relies on PostgreSQL 18+ features (native uuidv7()).
-- Fail early on an older server instead of later with an obscure error.
DO $$
BEGIN
    IF current_setting('server_version_num')::int < 180000 THEN
        RAISE EXCEPTION 'PostgreSQL 18 or newer is required, found %', version();
    END IF;
END
$$;
