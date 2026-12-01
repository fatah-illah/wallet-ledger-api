-- Least-privilege database role for the running application.
--
-- Flyway connects as the database OWNER (POSTGRES_USER) and creates every table. The app connects
-- as a separate role (POSTGRES_APP_USER, name passed in as a Flyway placeholder) that:
--   * owns nothing, so it cannot ALTER TABLE ... DISABLE TRIGGER, drop or change any table;
--   * is not a superuser, so it cannot SET session_replication_role = replica to skip triggers;
--   * may only SELECT and INSERT: no UPDATE, DELETE or TRUNCATE on any ledger table.
-- The role is created without a password (NOLOGIN). Secrets never live in migrations: at every
-- startup, after migrating, AppDatabaseRoleCallback sets LOGIN and the password from the
-- environment.
--
-- Every later migration that adds a table must GRANT the app only what it needs on that table.

-- ---------------------------------------------------------------------------------------------
-- The two places where the ledger itself must change a row now run with the OWNER's rights, so
-- the app needs no UPDATE privilege anywhere in the ledger.
-- ---------------------------------------------------------------------------------------------

-- Entry insert -> balance update (the trigger from V3). search_path is pinned, as for every
-- SECURITY DEFINER function, so no other schema can shadow ledger_accounts.
ALTER FUNCTION ledger_entries_apply_balance() SECURITY DEFINER SET search_path = pg_catalog, public;

-- Row lock for the funds check. SELECT ... FOR UPDATE needs UPDATE privilege; this function takes
-- the lock for the app without granting it. Locks are held until the caller's transaction ends.
CREATE FUNCTION ledger_lock_account(p_id uuid) RETURNS SETOF ledger_accounts
LANGUAGE sql SECURITY DEFINER SET search_path = pg_catalog, public AS $$
    SELECT * FROM ledger_accounts WHERE id = p_id FOR UPDATE
$$;
REVOKE EXECUTE ON FUNCTION ledger_lock_account(uuid) FROM PUBLIC;

-- ---------------------------------------------------------------------------------------------
-- The role and its grants.
-- ---------------------------------------------------------------------------------------------
DO $$
DECLARE
    v_role text := '${app_db_user}';
BEGIN
    IF v_role !~ '^[a-z_][a-z0-9_]{0,62}$' THEN
        RAISE EXCEPTION 'app role name % must match [a-z_][a-z0-9_]{0,62}', v_role;
    END IF;
    IF v_role = current_user THEN
        RAISE EXCEPTION 'the app role must not be the owner role that runs migrations';
    END IF;

    IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = v_role) THEN
        EXECUTE format(
            'CREATE ROLE %I NOLOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOINHERIT NOREPLICATION NOBYPASSRLS',
            v_role);
    END IF;

    -- Nobody but the owner and the app may connect; no one else may create temp tables.
    EXECUTE format('REVOKE ALL ON DATABASE %I FROM PUBLIC', current_database());
    EXECUTE format('GRANT CONNECT ON DATABASE %I TO %I', current_database(), v_role);
    EXECUTE format('GRANT USAGE ON SCHEMA public TO %I', v_role);

    EXECUTE format('GRANT SELECT, INSERT ON users TO %I', v_role);
    EXECUTE format(
        'GRANT SELECT, INSERT ON ledger_accounts, journal_transactions, ledger_entries TO %I',
        v_role);
    EXECUTE format('GRANT EXECUTE ON FUNCTION ledger_lock_account(uuid) TO %I', v_role);
END
$$;
