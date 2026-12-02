package io.github.fatahillah.walletledger.outbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.fatahillah.walletledger.support.ApiClient;
import io.github.fatahillah.walletledger.support.IntegrationTest;
import io.github.fatahillah.walletledger.support.OwnerDatabase;
import io.github.fatahillah.walletledger.transfer.TransferService;
import io.github.fatahillah.walletledger.wallet.TopUpService;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The outbox row of each posting, checked against the event contract (wallet-risk-service {@code
 * docs/events.md}, v1) field by field: one row per committed top-up or transfer, none for a failed,
 * rolled-back or replayed one, and rows that can only ever be marked published.
 */
@IntegrationTest
class OutboxIntegrationTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final DateTimeFormatter MILLIS_UTC =
      DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC);
  private static final String NOTE = "Rent for December";

  @LocalServerPort int port;
  @Autowired OwnerDatabase owner;
  @Autowired TopUpService topUps;
  @Autowired TransferService transfers;
  @Autowired OutboxEvents outbox;
  @Autowired TransactionTemplate transactions;
  @Autowired JdbcTemplate app;

  ApiClient api;
  JsonNode aliceUser;
  JsonNode bobUser;
  String alice;
  String bob;
  String aliceWallet;
  String aliceNumber;
  String bobWallet;
  String bobNumber;

  @BeforeEach
  void setUp() {
    api = new ApiClient(port);
    JsonNode a = api.registerNewUser("alice-password-1");
    JsonNode b = api.registerNewUser("bob-password-123");
    aliceUser = a.get("user");
    bobUser = b.get("user");
    alice = a.get("accessToken").asString();
    bob = b.get("accessToken").asString();
    JsonNode aw = api.post("/api/v1/wallets", "", alice).json();
    aliceWallet = aw.get("id").asString();
    aliceNumber = aw.get("walletNumber").asString();
    JsonNode bw = api.post("/api/v1/wallets", "", bob).json();
    bobWallet = bw.get("id").asString();
    bobNumber = bw.get("walletNumber").asString();
    assertThat(topUp(aliceWallet, alice, 100_000, UUID.randomUUID().toString()).status())
        .isEqualTo(201);
  }

  // ---- one row per committed posting, matching the contract ------------------------------------

  @Test
  void aTopUpWritesOneTopUpCompletedEvent() {
    var r = topUp(aliceWallet, alice, 15_000, UUID.randomUUID().toString());
    assertThat(r.status()).isEqualTo(201);
    String topUpId = r.json().get("id").asString();

    List<OutboxRow> rows = rows(aliceWallet);
    assertThat(rows).hasSize(2); // setUp's top-up and this one
    OutboxRow row = rows.getLast();
    assertColumns(row, "TopUpCompleted", aliceWallet, topUpId);

    JsonNode payload = row.value().get("payload");
    assertThat(payload.propertyNames())
        .containsExactlyInAnyOrder("topUpId", "walletId", "amount", "currency");
    assertUuidString(payload, "topUpId", topUpId);
    assertUuidString(payload, "walletId", aliceWallet);
    assertAmount(payload, 15_000);
    assertThat(payload.get("currency").isString()).isTrue();
    assertThat(payload.get("currency").asString()).isEqualTo("IDR");
    assertNoPersonalData(row);
  }

  @Test
  void aTransferWritesOneTransferCompletedEventKeyedByTheSender() {
    var r = transfer(alice, aliceWallet, bobNumber, 12_500, UUID.randomUUID().toString());
    assertThat(r.status()).isEqualTo(201);
    String transferId = r.json().get("id").asString();

    List<OutboxRow> rows = rows(aliceWallet);
    assertThat(rows)
        .extracting(OutboxRow::eventType)
        .containsExactly("TopUpCompleted", "TransferCompleted");
    assertThat(rows(bobWallet)).as("the recipient is not the key").isEmpty();
    OutboxRow row = rows.getLast();
    assertColumns(row, "TransferCompleted", aliceWallet, transferId);

    JsonNode payload = row.value().get("payload");
    assertThat(payload.propertyNames())
        .containsExactlyInAnyOrder(
            "transferId", "fromWalletId", "toWalletId", "amount", "currency");
    assertUuidString(payload, "transferId", transferId);
    assertUuidString(payload, "fromWalletId", aliceWallet);
    assertUuidString(payload, "toWalletId", bobWallet);
    assertAmount(payload, 12_500);
    assertThat(payload.get("currency").isString()).isTrue();
    assertThat(payload.get("currency").asString()).isEqualTo("IDR");
    assertNoPersonalData(row);
  }

  // ---- no row when nothing is posted -----------------------------------------------------------

  @Test
  void insufficientFundsWritesNoEvent() {
    var r = transfer(alice, aliceWallet, bobNumber, 100_001, UUID.randomUUID().toString());
    assertThat(r.status()).isEqualTo(422);
    assertThat(r.json().get("code").asString()).isEqualTo("INSUFFICIENT_FUNDS");

    assertThat(rows(aliceWallet))
        .extracting(OutboxRow::eventType)
        .containsExactly("TopUpCompleted");
    assertThat(transferEventsTo(bobWallet)).isZero();
  }

  @Test
  void aFrozenWalletWritesNoEvent() {
    String admin = api.loginAsAdmin();
    assertThat(freeze(bobWallet, admin).status()).isEqualTo(200);
    var toFrozen = transfer(alice, aliceWallet, bobNumber, 1_000, UUID.randomUUID().toString());
    assertThat(toFrozen.json().get("code").asString()).isEqualTo("WALLET_FROZEN");

    assertThat(freeze(aliceWallet, admin).status()).isEqualTo(200);
    var topUpFrozen = topUp(aliceWallet, alice, 1_000, UUID.randomUUID().toString());
    assertThat(topUpFrozen.json().get("code").asString()).isEqualTo("WALLET_FROZEN");
    var fromFrozen = transfer(alice, aliceWallet, bobNumber, 1_000, UUID.randomUUID().toString());
    assertThat(fromFrozen.json().get("code").asString()).isEqualTo("WALLET_FROZEN");

    assertThat(rows(aliceWallet))
        .extracting(OutboxRow::eventType)
        .containsExactly("TopUpCompleted");
    assertThat(rows(bobWallet)).isEmpty();
    assertThat(transferEventsTo(bobWallet)).isZero();
  }

  @Test
  void aRolledBackPostingLeavesNoEvent() {
    UUID aliceId = UUID.fromString(aliceUser.get("id").asString());
    Long writtenInTransaction =
        transactions.execute(status -> {
          long before = outboxRowsInserted();
          topUps.topUp(UUID.fromString(aliceWallet), aliceId, 5_000);
          transfers.transfer(aliceId, UUID.fromString(aliceWallet), bobNumber, 3_000, NOTE);
          status.setRollbackOnly();
          // Proof that both rows were written in this transaction before it rolled back.
          return outboxRowsInserted() - before;
        });
    assertThat(writtenInTransaction).isEqualTo(2);

    assertThat(rows(aliceWallet))
        .extracting(OutboxRow::eventType)
        .containsExactly("TopUpCompleted");
    assertThat(transferEventsTo(bobWallet)).isZero();
    assertThat(balance(aliceWallet, alice)).isEqualTo(100_000);
  }

  @Test
  void anIdempotentReplayWritesNoSecondEvent() {
    String topUpKey = UUID.randomUUID().toString();
    assertThat(topUp(aliceWallet, alice, 2_000, topUpKey).status()).isEqualTo(201);
    var replayedTopUp = topUp(aliceWallet, alice, 2_000, topUpKey);
    assertThat(replayedTopUp.status()).isEqualTo(201);
    assertThat(replayedTopUp.header("Idempotent-Replayed")).isEqualTo("true");

    String transferKey = UUID.randomUUID().toString();
    assertThat(transfer(alice, aliceWallet, bobNumber, 700, transferKey).status()).isEqualTo(201);
    var replayedTransfer = transfer(alice, aliceWallet, bobNumber, 700, transferKey);
    assertThat(replayedTransfer.status()).isEqualTo(201);
    assertThat(replayedTransfer.header("Idempotent-Replayed")).isEqualTo("true");

    assertThat(rows(aliceWallet))
        .extracting(OutboxRow::eventType)
        .containsExactly("TopUpCompleted", "TopUpCompleted", "TransferCompleted");
  }

  @Test
  void eventsCannotBeWrittenOutsideAPostingTransaction() {
    assertThatThrownBy(() -> outbox.topUpCompleted(UUID.randomUUID()))
        .isInstanceOf(IllegalTransactionStateException.class);
    assertThatThrownBy(() -> outbox.transferCompleted(UUID.randomUUID()))
        .isInstanceOf(IllegalTransactionStateException.class);
  }

  // ---- the table guard (holds for the owner too) -----------------------------------------------

  @Test
  void rowsCannotBeDeletedOrTruncatedEvenByTheOwner() {
    String eventId = rows(aliceWallet).getFirst().eventId();
    assertRejected(
        () -> owner.jdbc().update("DELETE FROM outbox_events WHERE event_id = ?::uuid", eventId),
        "outbox_events rows cannot be removed (DELETE)");
    assertRejected(
        () -> owner.jdbc().execute("TRUNCATE outbox_events"),
        "outbox_events rows cannot be removed (TRUNCATE)");
    assertThat(rows(aliceWallet)).hasSize(1);
  }

  @Test
  void theOnlyChangeIsSettingPublishedAtOnceFromNull() {
    String eventId = rows(aliceWallet).getFirst().eventId();
    String onlyChange = "the only allowed change is setting published_at once, from null";

    assertRejected(
        () ->
            owner
                .jdbc()
                .update(
                    "UPDATE outbox_events SET value = value || '{\"x\":1}' WHERE event_id = ?::uuid",
                    eventId),
        onlyChange);
    assertRejected(
        () ->
            owner
                .jdbc()
                .update(
                    "UPDATE outbox_events SET published_at = now(), occurred_at = now()"
                        + " WHERE event_id = ?::uuid",
                    eventId),
        onlyChange);

    assertThat(
            owner
                .jdbc()
                .update(
                    "UPDATE outbox_events SET published_at = now() WHERE event_id = ?::uuid",
                    eventId))
        .isEqualTo(1);
    assertThat(rows(aliceWallet).getFirst().publishedAt()).isNotNull();

    assertRejected(
        () ->
            owner
                .jdbc()
                .update(
                    "UPDATE outbox_events SET published_at = now() WHERE event_id = ?::uuid",
                    eventId),
        onlyChange);
    assertRejected(
        () ->
            owner
                .jdbc()
                .update(
                    "UPDATE outbox_events SET published_at = NULL WHERE event_id = ?::uuid",
                    eventId),
        onlyChange);
  }

  @Test
  void rowsAreInsertedUnpublished() {
    OutboxRow existing = rows(aliceWallet).getFirst();
    assertRejected(
        () ->
            owner
                .jdbc()
                .update(
                    """
                    INSERT INTO outbox_events
                        (event_id, event_type, schema_version, wallet_id, value, occurred_at,
                         published_at)
                    SELECT uuidv7(), event_type, schema_version, wallet_id, value, occurred_at, now()
                    FROM outbox_events WHERE event_id = ?::uuid\
                    """,
                    existing.eventId()),
        "outbox events are inserted unpublished");
  }

  // ---- helpers --------------------------------------------------------------------------------

  private record OutboxRow(
      String eventId,
      String eventType,
      int schemaVersion,
      String walletId,
      JsonNode value,
      OffsetDateTime occurredAt,
      OffsetDateTime createdAt,
      OffsetDateTime publishedAt) {}

  /** The wallet's events (rows keyed by it), oldest first. */
  private List<OutboxRow> rows(String walletId) {
    return owner
        .jdbc()
        .query(
            """
            SELECT event_id::text, event_type, schema_version, wallet_id::text, value::text,
                   occurred_at, created_at, published_at
            FROM outbox_events WHERE wallet_id = ?::uuid ORDER BY event_id\
            """,
            (rs, i) ->
                new OutboxRow(
                    rs.getString(1),
                    rs.getString(2),
                    rs.getInt(3),
                    rs.getString(4),
                    JSON.readTree(rs.getString(5)),
                    rs.getObject(6, OffsetDateTime.class),
                    rs.getObject(7, OffsetDateTime.class),
                    rs.getObject(8, OffsetDateTime.class)),
            walletId);
  }

  private long transferEventsTo(String walletId) {
    Long n =
        owner
            .jdbc()
            .queryForObject(
                "SELECT count(*) FROM outbox_events WHERE value -> 'payload' ->> 'toWalletId' = ?",
                Long.class,
                walletId);
    return n == null ? 0 : n;
  }

  /**
   * This connection's not-yet-flushed insert count for outbox_events: what was inserted, which a
   * rolled-back transaction leaves no other trace of. It can include earlier transactions on the
   * same connection, so callers take the difference within one transaction, where nothing is
   * flushed.
   */
  private long outboxRowsInserted() {
    Long n =
        app.queryForObject(
            "SELECT pg_stat_get_xact_tuples_inserted('outbox_events'::regclass)", Long.class);
    return n == null ? 0 : n;
  }

  /** The envelope and the columns: same values, contract types, nothing extra. */
  private void assertColumns(OutboxRow row, String eventType, String walletId, String journalId) {
    JsonNode v = row.value();
    assertThat(v.propertyNames())
        .containsExactlyInAnyOrder(
            "eventId", "eventType", "schemaVersion", "occurredAt", "walletId", "payload");

    assertThat(v.get("eventId").isString()).isTrue();
    UUID eventId = UUID.fromString(v.get("eventId").asString());
    assertThat(eventId.version()).as("UUIDv7").isEqualTo(7);
    assertThat(eventId.toString()).isEqualTo(row.eventId());

    assertThat(v.get("eventType").isString()).isTrue();
    assertThat(v.get("eventType").asString()).isEqualTo(eventType).isEqualTo(row.eventType());

    assertThat(v.get("schemaVersion").isInt()).as("schemaVersion is a JSON integer").isTrue();
    assertThat(v.get("schemaVersion").asInt()).isEqualTo(1).isEqualTo(row.schemaVersion());

    assertUuidString(v, "walletId", walletId);
    assertThat(row.walletId()).as("Kafka key = walletId").isEqualTo(walletId);

    // occurredAt: the journal's created_at, UTC, exactly 3 fractional digits and a Z.
    OffsetDateTime journalCreatedAt =
        owner
            .jdbc()
            .queryForObject(
                "SELECT created_at FROM journal_transactions WHERE id = ?::uuid",
                OffsetDateTime.class,
                journalId);
    var truncated = journalCreatedAt.toInstant().truncatedTo(ChronoUnit.MILLIS);
    assertThat(v.get("occurredAt").isString()).isTrue();
    assertThat(v.get("occurredAt").asString())
        .matches("\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}\\.\\d{3}Z")
        .isEqualTo(MILLIS_UTC.format(truncated));
    assertThat(row.occurredAt().toInstant()).isEqualTo(truncated);

    assertThat(v.get("payload").isObject()).isTrue();
    assertThat(row.publishedAt()).as("unpublished").isNull();
    assertThat(row.createdAt()).isNotNull();
  }

  private static void assertUuidString(JsonNode node, String field, String expected) {
    assertThat(node.get(field).isString()).as(field + " is a string").isTrue();
    assertThat(node.get(field).asString()).as(field).isEqualTo(expected);
  }

  private static void assertAmount(JsonNode payload, long expected) {
    JsonNode amount = payload.get("amount");
    assertThat(amount.isIntegralNumber()).as("amount is a JSON integer").isTrue();
    assertThat(amount.asLong()).isEqualTo(expected);
  }

  /** No names, emails, wallet numbers or notes anywhere in the value. */
  private void assertNoPersonalData(OutboxRow row) {
    String text = row.value().toString();
    assertThat(text)
        .doesNotContain(aliceNumber)
        .doesNotContain(bobNumber)
        .doesNotContain(aliceUser.get("email").asString())
        .doesNotContain(bobUser.get("email").asString())
        .doesNotContain(aliceUser.get("fullName").asString())
        .doesNotContain(NOTE);
  }

  private ApiClient.Response topUp(String walletId, String token, long amount, String key) {
    return api.postWithKey(
        "/api/v1/wallets/" + walletId + "/top-ups", "{\"amount\":" + amount + "}", token, key);
  }

  private ApiClient.Response transfer(
      String token, String from, String toNumber, long amount, String key) {
    return api.postWithKey(
        "/api/v1/transfers",
        "{\"fromWalletId\":\"%s\",\"toWalletNumber\":\"%s\",\"amount\":%d,\"note\":\"%s\"}"
            .formatted(from, toNumber, amount, NOTE),
        token,
        key);
  }

  private ApiClient.Response freeze(String walletId, String admin) {
    return api.post(
        "/api/v1/admin/wallets/" + walletId + "/freeze", "{\"reason\":\"Test freeze\"}", admin);
  }

  private long balance(String walletId, String token) {
    return api.get("/api/v1/wallets/" + walletId, token).json().get("balance").asLong();
  }

  private static void assertRejected(ThrowingCallable statement, String reason) {
    assertThatThrownBy(statement).rootCause().hasMessageContaining(reason);
  }
}
