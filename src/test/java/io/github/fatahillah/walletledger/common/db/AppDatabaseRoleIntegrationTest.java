package io.github.fatahillah.walletledger.common.db;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.fatahillah.walletledger.ledger.JournalType;
import io.github.fatahillah.walletledger.ledger.LedgerAccountService;
import io.github.fatahillah.walletledger.ledger.Posting;
import io.github.fatahillah.walletledger.ledger.PostingService;
import io.github.fatahillah.walletledger.ledger.SystemAccount;
import io.github.fatahillah.walletledger.support.ApiClient;
import io.github.fatahillah.walletledger.support.IntegrationTest;
import io.github.fatahillah.walletledger.support.OwnerDatabase;
import io.github.fatahillah.walletledger.support.TestcontainersConfiguration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * The app's own database connection (the autowired JdbcTemplate, the same pool the services use)
 * runs as a least-privilege role: SELECT/INSERT only, owns nothing, and cannot switch off the
 * ledger triggers in any way.
 */
@IntegrationTest
class AppDatabaseRoleIntegrationTest {

  @LocalServerPort int port;
  @Autowired JdbcTemplate app;
  @Autowired OwnerDatabase owner;
  @Autowired PostingService posting;
  @Autowired LedgerAccountService accounts;

  UUID journalId;
  UUID walletAccountId;

  @BeforeEach
  void setUp() {
    walletAccountId = accounts.openWalletAccount().id();
    UUID clearing = accounts.get(SystemAccount.TOPUP_CLEARING).id();
    journalId =
        posting
            .post(
                JournalType.TOPUP,
                "Top-up",
                List.of(new Posting(clearing, -700), new Posting(walletAccountId, 700)))
            .id();
  }

  @Test
  void appConnectsAsANonOwnerRoleWithNoSpecialAttributes() {
    Map<String, Object> role =
        app.queryForMap(
            """
            SELECT current_user AS name, rolsuper, rolcreaterole, rolcreatedb, rolreplication,
                   rolbypassrls, rolinherit
            FROM pg_roles WHERE rolname = current_user\
            """);

    assertThat(role.get("name")).isEqualTo(TestcontainersConfiguration.APP_DB_USER);
    assertThat(role)
        .containsEntry("rolsuper", false)
        .containsEntry("rolcreaterole", false)
        .containsEntry("rolcreatedb", false)
        .containsEntry("rolreplication", false)
        .containsEntry("rolbypassrls", false)
        .containsEntry("rolinherit", false);
    assertThat(
            app.queryForObject(
                """
                SELECT count(*) FROM pg_class
                WHERE relowner = (SELECT oid FROM pg_roles WHERE rolname = current_user)\
                """,
                Long.class))
        .as("objects owned by the app role")
        .isZero();
    assertThat(
            app.queryForObject(
                "SELECT pg_has_role(current_user, ?, 'MEMBER')", Boolean.class, owner.user()))
        .as("app role is a member of the owner role")
        .isFalse();
  }

  @Test
  void appHasExactlyTheseTableGrants() {
    // SELECT/INSERT everywhere; the only DELETE is on idempotency_keys (expiry), never the ledger.
    // UPDATE is column-level (see the next test), so it isn't listed here.
    var privileges =
        owner
            .jdbc()
            .queryForList(
                """
                SELECT table_name || ':' || privilege_type
                FROM information_schema.role_table_grants
                WHERE grantee = ?
                ORDER BY 1\
                """,
                String.class,
                TestcontainersConfiguration.APP_DB_USER);

    assertThat(privileges)
        .containsExactlyInAnyOrder(
            "idempotency_keys:DELETE",
            "idempotency_keys:INSERT",
            "idempotency_keys:SELECT",
            "journal_transactions:INSERT",
            "journal_transactions:SELECT",
            "ledger_accounts:INSERT",
            "ledger_accounts:SELECT",
            "ledger_entries:INSERT",
            "ledger_entries:SELECT",
            "outbox_events:INSERT",
            "outbox_events:SELECT",
            "transfers:INSERT",
            "transfers:SELECT",
            "users:INSERT",
            "users:SELECT",
            "wallet_status_events:INSERT",
            "wallet_status_events:SELECT",
            "wallets:INSERT",
            "wallets:SELECT");
  }

  @Test
  void theOnlyUpdatePrivilegesAreWalletStatusAndOutboxPublishedAt() {
    var columns =
        owner
            .jdbc()
            .queryForList(
                """
                SELECT c.table_name || '.' || c.column_name
                FROM information_schema.columns c
                WHERE c.table_schema = 'public'
                  AND has_column_privilege(?, c.table_name, c.column_name, 'UPDATE')
                ORDER BY 1\
                """,
                String.class,
                TestcontainersConfiguration.APP_DB_USER);
    assertThat(columns).containsExactly("outbox_events.published_at", "wallets.status");

    assertDenied(
        () -> app.update("UPDATE wallets SET owner_id = owner_id"),
        "permission denied for table wallets");
    assertDenied(
        () -> app.update("UPDATE transfers SET amount = 1"),
        "permission denied for table transfers");
  }

  @Test
  void appCannotUpdateDeleteOrTruncateLedgerEntries() {
    assertDenied(
        () -> app.update("UPDATE ledger_entries SET amount = 1 WHERE journal_id = ?", journalId),
        "permission denied for table ledger_entries");
    assertDenied(
        () -> app.update("DELETE FROM ledger_entries WHERE journal_id = ?", journalId),
        "permission denied for table ledger_entries");
    assertDenied(
        () -> app.execute("TRUNCATE ledger_entries"), "permission denied for table ledger_entries");
  }

  @Test
  void appCannotChangeJournalsOrAccounts() {
    assertDenied(
        () ->
            app.update("UPDATE journal_transactions SET description = 'x' WHERE id = ?", journalId),
        "permission denied for table journal_transactions");
    assertDenied(
        () -> app.update("DELETE FROM journal_transactions WHERE id = ?", journalId),
        "permission denied for table journal_transactions");
    assertDenied(
        () ->
            app.update(
                "UPDATE ledger_accounts SET balance = 1000000 WHERE id = ?", walletAccountId),
        "permission denied for table ledger_accounts");
    assertDenied(
        () -> app.update("DELETE FROM ledger_accounts WHERE id = ?", walletAccountId),
        "permission denied for table ledger_accounts");
    assertDenied(
        () -> app.queryForList("SELECT id FROM ledger_accounts FOR UPDATE"),
        "permission denied for table ledger_accounts");
  }

  @Test
  void appCanOnlyWriteReadAndMarkOutboxEventsPublished() {
    // A top-up through the API writes one event, as the app role.
    var api = new ApiClient(port);
    String token = api.registerNewUser("role-test-pw-1").get("accessToken").asString();
    String wallet = api.post("/api/v1/wallets", "", token).json().get("id").asString();
    assertThat(
            api.post("/api/v1/wallets/" + wallet + "/top-ups", "{\"amount\":10}", token).status())
        .isEqualTo(201);

    // SELECT and UPDATE (published_at) for the publisher; the V9 trigger still allows only
    // setting published_at once, from null.
    String eventId =
        app.queryForObject(
            "SELECT event_id::text FROM outbox_events WHERE wallet_id = ?::uuid",
            String.class,
            wallet);
    String markPublished =
        "UPDATE outbox_events SET published_at = clock_timestamp() WHERE event_id = ?::uuid";
    assertThat(app.update(markPublished, eventId)).isEqualTo(1);
    assertDenied(
        () -> app.update(markPublished, eventId),
        "the only allowed change is setting published_at once, from null");
    assertDenied(
        () ->
            app.update(
                "UPDATE outbox_events SET published_at = NULL WHERE event_id = ?::uuid", eventId),
        "the only allowed change is setting published_at once, from null");

    // No other column, no removal, no switching off the guard.
    assertDenied(
        () -> app.update("UPDATE outbox_events SET value = value"),
        "permission denied for table outbox_events");
    assertDenied(
        () -> app.update("DELETE FROM outbox_events"), "permission denied for table outbox_events");
    assertDenied(
        () -> app.execute("TRUNCATE outbox_events"), "permission denied for table outbox_events");
    assertDenied(
        () -> app.execute("ALTER TABLE outbox_events DISABLE TRIGGER outbox_events_guard"),
        "must be owner of table outbox_events");
  }

  @Test
  void appCannotDisableTriggers() {
    assertDenied(
        () -> app.execute("ALTER TABLE ledger_entries DISABLE TRIGGER ledger_entries_append_only"),
        "must be owner of table ledger_entries");
    assertDenied(
        () -> app.execute("ALTER TABLE ledger_entries DISABLE TRIGGER ALL"),
        "must be owner of table ledger_entries");
    assertDenied(
        () -> app.execute("ALTER TABLE ledger_accounts DISABLE TRIGGER ledger_accounts_guard"),
        "must be owner of table ledger_accounts");
    assertDenied(
        () -> app.execute("DROP TRIGGER ledger_entries_append_only ON ledger_entries"),
        "must be owner of relation ledger_entries");
    // The other way to skip triggers: replica mode, which needs superuser.
    assertDenied(
        () -> app.execute("SET session_replication_role = replica"),
        "permission denied to set parameter");
  }

  @Test
  void appCannotCreateObjectsOrReadTheMigrationHistory() {
    assertDenied(
        () -> app.execute("CREATE TABLE sneaky (id int)"), "permission denied for schema public");
    assertDenied(
        () -> app.execute("CREATE TEMP TABLE sneaky (id int)"),
        "permission denied to create temporary tables");
    assertDenied(
        () -> app.queryForList("SELECT * FROM flyway_schema_history"),
        "permission denied for table flyway_schema_history");
  }

  @Test
  void appCanStillPostThroughTheService() {
    // setUp already posted as the app role; the balance came from the owner-rights trigger.
    assertThat(accounts.get(walletAccountId).balance()).isEqualTo(700);
  }

  private static void assertDenied(ThrowingCallable statement, String reason) {
    assertThatThrownBy(statement).rootCause().hasMessageContaining(reason);
  }
}
