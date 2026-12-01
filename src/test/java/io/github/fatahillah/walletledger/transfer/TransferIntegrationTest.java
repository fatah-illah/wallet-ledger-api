package io.github.fatahillah.walletledger.transfer;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.fatahillah.walletledger.ledger.ReconciliationService;
import io.github.fatahillah.walletledger.support.ApiClient;
import io.github.fatahillah.walletledger.support.IntegrationTest;
import io.github.fatahillah.walletledger.support.OwnerDatabase;
import io.github.fatahillah.walletledger.wallet.WalletNumber;
import java.security.SecureRandom;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

@IntegrationTest
class TransferIntegrationTest {

  private static final String TRANSFERS = "/api/v1/transfers";

  @LocalServerPort int port;
  @Autowired OwnerDatabase owner;
  @Autowired ReconciliationService reconciliation;

  ApiClient api;
  String alice;
  String bob;
  String carol;
  String aliceWallet;
  String aliceNumber;
  String bobWallet;
  String bobNumber;

  @BeforeEach
  void setUp() {
    api = new ApiClient(port);
    alice = api.registerNewUser("alice-password-1").get("accessToken").asString();
    bob = api.registerNewUser("bob-password-123").get("accessToken").asString();
    carol = api.registerNewUser("carol-password-1").get("accessToken").asString();
    JsonNode a = api.post("/api/v1/wallets", "", alice).json();
    aliceWallet = a.get("id").asString();
    aliceNumber = a.get("walletNumber").asString();
    JsonNode b = api.post("/api/v1/wallets", "", bob).json();
    bobWallet = b.get("id").asString();
    bobNumber = b.get("walletNumber").asString();
    api.post("/api/v1/wallets/" + aliceWallet + "/top-ups", "{\"amount\":100000}", alice);
  }

  // ---- happy path -----------------------------------------------------------------------------

  @Test
  void transferMovesMoneyAndRecordsIt() {
    var r = transfer(alice, aliceWallet, bobNumber, 30_000, "\"  Lunch  \"");

    assertThat(r.status()).isEqualTo(201);
    JsonNode t = r.json();
    String id = t.get("id").asString();
    assertThat(r.header("Location")).isEqualTo(TRANSFERS + "/" + id);
    assertThat(t.get("direction").asString()).isEqualTo("OUTGOING");
    assertThat(t.get("walletId").asString()).isEqualTo(aliceWallet);
    assertThat(t.get("fromWalletNumber").asString()).isEqualTo(aliceNumber);
    assertThat(t.get("toWalletNumber").asString()).isEqualTo(bobNumber);
    assertThat(t.get("amount").asLong()).isEqualTo(30_000);
    assertThat(t.get("note").asString()).isEqualTo("Lunch");

    assertThat(balance(aliceWallet, alice)).isEqualTo(70_000);
    assertThat(balance(bobWallet, bob)).isEqualTo(30_000);

    // One TRANSFER journal, sender -X and recipient +X; the transfer row shares its id.
    assertThat(
            owner
                .jdbc()
                .queryForObject(
                    "SELECT type FROM journal_transactions WHERE id = ?::uuid", String.class, id))
        .isEqualTo("TRANSFER");
    assertThat(
            owner
                .jdbc()
                .queryForList(
                    """
                    SELECT w.id::text AS wallet, e.amount
                    FROM ledger_entries e JOIN wallets w ON w.ledger_account_id = e.account_id
                    WHERE e.journal_id = ?::uuid ORDER BY e.amount\
                    """,
                    id))
        .containsExactly(
            Map.of("wallet", aliceWallet, "amount", -30_000L),
            Map.of("wallet", bobWallet, "amount", 30_000L));
    assertThat(
            owner
                .jdbc()
                .queryForMap(
                    "SELECT from_wallet_id::text AS f, to_wallet_id::text AS t, amount, note"
                        + " FROM transfers WHERE id = ?::uuid",
                    id))
        .containsEntry("f", aliceWallet)
        .containsEntry("t", bobWallet)
        .containsEntry("amount", 30_000L)
        .containsEntry("note", "Lunch");
    assertThat(reconciliation.run().balanced()).isTrue();
  }

  @Test
  void noteIsOptionalAndBlankMeansNone() {
    assertThat(transfer(alice, aliceWallet, bobNumber, 1, null).json().get("note").isNull())
        .isTrue();
    assertThat(transfer(alice, aliceWallet, bobNumber, 1, "\"   \"").json().get("note").isNull())
        .isTrue();
  }

  // ---- business rules -------------------------------------------------------------------------

  @Test
  void insufficientFundsIsRejectedAndNothingIsWritten() {
    Counts before = counts();

    var r = transfer(alice, aliceWallet, bobNumber, 100_001, null);

    assertThat(r.status()).isEqualTo(422);
    assertThat(r.json().get("code").asString()).isEqualTo("INSUFFICIENT_FUNDS");
    assertThat(counts()).isEqualTo(before);
    assertThat(balance(aliceWallet, alice)).isEqualTo(100_000);
    assertThat(balance(bobWallet, bob)).isZero();

    // Sending exactly the whole balance is fine.
    assertThat(transfer(alice, aliceWallet, bobNumber, 100_000, null).status()).isEqualTo(201);
    assertThat(balance(aliceWallet, alice)).isZero();
  }

  @Test
  void transferToTheSameWalletIsRejected() {
    Counts before = counts();
    var r = transfer(alice, aliceWallet, aliceNumber, 100, null);

    assertThat(r.status()).isEqualTo(422);
    assertThat(r.json().get("code").asString()).isEqualTo("SAME_WALLET");
    assertThat(counts()).isEqualTo(before);
  }

  @Test
  void transferBetweenTwoOfMyOwnWalletsIsAllowed() {
    String second = api.post("/api/v1/wallets", "", alice).json().get("id").asString();
    var r = transfer(alice, aliceWallet, numberOf(second, alice), 2_500, null);

    assertThat(r.status()).isEqualTo(201);
    assertThat(balance(second, alice)).isEqualTo(2_500);
  }

  @Test
  void unknownWalletNumberIsRejected() {
    String unused = WalletNumber.generate(new SecureRandom()); // valid checksum, not assigned
    var r = transfer(alice, aliceWallet, unused, 100, null);

    assertThat(r.status()).isEqualTo(422);
    assertThat(r.json().get("code").asString()).isEqualTo("RECIPIENT_NOT_FOUND");
  }

  @Test
  void mistypedWalletNumberFailsTheChecksumBeforeAnyLookup() {
    char last = bobNumber.charAt(9);
    String typo = bobNumber.substring(0, 9) + (char) ('0' + (last - '0' + 1) % 10);

    var r = transfer(alice, aliceWallet, typo, 100, null);

    assertThat(r.status()).isEqualTo(400);
    assertThat(r.json().get("code").asString()).isEqualTo("VALIDATION_FAILED");
    assertThat(r.json().get("errors").get(0).get("field").asString()).isEqualTo("toWalletNumber");
  }

  @Test
  void amountLimitIsEnforced() {
    var r = transfer(alice, aliceWallet, bobNumber, 50_000_001, null);
    assertThat(r.status()).isEqualTo(422);
    assertThat(r.json().get("code").asString()).isEqualTo("AMOUNT_LIMIT_EXCEEDED");
    assertThat(r.json().get("detail").asString())
        .isEqualTo("A transfer can be at most 50000000 IDR");
    // The maximum itself passes the limit (and then fails on funds, which proves the order).
    var max = transfer(alice, aliceWallet, bobNumber, 50_000_000, null);
    assertThat(max.json().get("code").asString()).isEqualTo("INSUFFICIENT_FUNDS");
  }

  @Test
  void frozenWalletsCanNeitherSendNorReceive() {
    Counts before = counts();

    setStatus(aliceWallet, "FROZEN");
    var send = transfer(alice, aliceWallet, bobNumber, 100, null);
    assertThat(send.status()).isEqualTo(422);
    assertThat(send.json().get("code").asString()).isEqualTo("WALLET_FROZEN");
    assertThat(send.json().get("detail").asString())
        .isEqualTo("Your wallet is frozen and cannot send transfers");
    setStatus(aliceWallet, "ACTIVE");

    setStatus(bobWallet, "FROZEN");
    var receive = transfer(alice, aliceWallet, bobNumber, 100, null);
    assertThat(receive.status()).isEqualTo(422);
    assertThat(receive.json().get("code").asString()).isEqualTo("WALLET_FROZEN");
    assertThat(receive.json().get("detail").asString())
        .isEqualTo("The destination wallet cannot receive transfers");

    assertThat(counts()).isEqualTo(before);
    assertThat(balance(aliceWallet, alice)).isEqualTo(100_000);
  }

  @Test
  void invalidRequestsAreRejectedAndWriteNothing() {
    Counts before = counts();
    String validNumber = "\"" + bobNumber + "\"";
    String tooLongNote = "\"" + "x".repeat(141) + "\"";
    List<Map.Entry<String, String>> cases =
        List.of(
            Map.entry("{}", "VALIDATION_FAILED"),
            Map.entry(body(aliceWallet, validNumber, "0", null), "VALIDATION_FAILED"),
            Map.entry(body(aliceWallet, validNumber, "-5", null), "VALIDATION_FAILED"),
            Map.entry(body(aliceWallet, validNumber, "10", tooLongNote), "VALIDATION_FAILED"),
            Map.entry(body(aliceWallet, validNumber, "10", "\"bell\\u0007\""), "VALIDATION_FAILED"),
            Map.entry(body(aliceWallet, "\"1234\"", "10", null), "VALIDATION_FAILED"),
            Map.entry(body(aliceWallet, validNumber, "10.5", null), "MALFORMED_REQUEST"),
            Map.entry(body("not-a-uuid", validNumber, "10", null), "MALFORMED_REQUEST"));

    for (var c : cases) {
      var r = api.post(TRANSFERS, c.getKey(), alice);
      assertThat(r.status()).as(c.getKey()).isEqualTo(400);
      assertThat(r.json().get("code").asString()).as(c.getKey()).isEqualTo(c.getValue());
    }
    assertThat(counts()).isEqualTo(before);
  }

  @Test
  void numbersAreNotAcceptedForStringFields() {
    for (String field : List.of("note", "toWalletNumber")) {
      String json =
          "{\"fromWalletId\":\"%s\",\"toWalletNumber\":\"%s\",\"amount\":10,\"%s\":42}"
              .formatted(aliceWallet, bobNumber, field);
      var r = api.post(TRANSFERS, json, alice);
      assertThat(r.status()).as(field).isEqualTo(400);
      assertThat(r.json().get("code").asString()).isEqualTo("MALFORMED_REQUEST");
      assertThat(r.json().get("detail").asString())
          .isEqualTo("Field '" + field + "' must be a string");
    }
  }

  // ---- ownership and visibility ---------------------------------------------------------------

  @Test
  void cannotSendFromSomeoneElsesWalletAndNothingIsWritten() {
    Counts before = counts();

    var foreign = transfer(bob, aliceWallet, bobNumber, 100, null);
    var missing = transfer(bob, UUID.randomUUID().toString(), bobNumber, 100, null);

    assertThat(foreign.status()).isEqualTo(404);
    assertThat(foreign.json().get("code").asString()).isEqualTo("RESOURCE_NOT_FOUND");
    assertThat(withoutRequestSpecificFields(foreign.json()))
        .isEqualTo(withoutRequestSpecificFields(missing.json()));
    assertThat(counts()).isEqualTo(before);
    assertThat(balance(aliceWallet, alice)).isEqualTo(100_000);
  }

  @Test
  void senderSeesTheOutgoingView() {
    String id =
        transfer(alice, aliceWallet, bobNumber, 5_000, "\"Rent\"").json().get("id").asString();

    var r = api.get(TRANSFERS + "/" + id, alice);

    assertThat(r.status()).isEqualTo(200);
    assertThat(r.json().get("direction").asString()).isEqualTo("OUTGOING");
    assertThat(r.json().get("walletId").asString()).isEqualTo(aliceWallet);
    assertThat(r.json().get("toWalletNumber").asString()).isEqualTo(bobNumber);
    assertThat(r.body()).doesNotContain(bobWallet);
  }

  @Test
  void recipientSeesTheIncomingViewWithoutTheSendersWalletIdOrBalance() {
    String id =
        transfer(alice, aliceWallet, bobNumber, 5_000, "\"Rent\"").json().get("id").asString();

    var r = api.get(TRANSFERS + "/" + id, bob);

    assertThat(r.status()).isEqualTo(200);
    JsonNode t = r.json();
    assertThat(t.get("direction").asString()).isEqualTo("INCOMING");
    assertThat(t.get("walletId").asString()).isEqualTo(bobWallet);
    assertThat(t.get("fromWalletNumber").asString()).isEqualTo(aliceNumber);
    assertThat(t.get("amount").asLong()).isEqualTo(5_000);
    assertThat(t.get("note").asString()).isEqualTo("Rent");
    assertThat(r.body()).doesNotContain(aliceWallet);
    assertThat(t.has("balance")).isFalse();
  }

  @Test
  void aThirdUserGetsNotFoundExactlyLikeAMissingTransfer() {
    String id = transfer(alice, aliceWallet, bobNumber, 5_000, null).json().get("id").asString();

    var foreign = api.get(TRANSFERS + "/" + id, carol);
    var missing = api.get(TRANSFERS + "/" + UUID.randomUUID(), carol);

    assertThat(foreign.status()).isEqualTo(404);
    assertThat(withoutRequestSpecificFields(foreign.json()))
        .isEqualTo(withoutRequestSpecificFields(missing.json()));
  }

  @Test
  void aTopUpJournalIdIsNotATransfer() {
    String topUpId =
        api.post("/api/v1/wallets/" + aliceWallet + "/top-ups", "{\"amount\":1}", alice)
            .json()
            .get("id")
            .asString();
    assertThat(api.get(TRANSFERS + "/" + topUpId, alice).status()).isEqualTo(404);
  }

  @Test
  void transfersRequireAToken() {
    assertThat(transfer(null, aliceWallet, bobNumber, 1, null).status()).isEqualTo(401);
    assertThat(api.get(TRANSFERS + "/" + UUID.randomUUID(), null).status()).isEqualTo(401);
  }

  // ---- helpers --------------------------------------------------------------------------------

  private ApiClient.Response transfer(
      @Nullable String token,
      String from,
      String toNumber,
      long amount,
      @Nullable String noteJson) {
    return api.post(
        TRANSFERS, body(from, "\"" + toNumber + "\"", String.valueOf(amount), noteJson), token);
  }

  private static String body(
      String from, String toNumberJson, String amountJson, @Nullable String noteJson) {
    return "{\"fromWalletId\":\"%s\",\"toWalletNumber\":%s,\"amount\":%s%s}"
        .formatted(from, toNumberJson, amountJson, noteJson == null ? "" : ",\"note\":" + noteJson);
  }

  private long balance(String walletId, String token) {
    return api.get("/api/v1/wallets/" + walletId, token).json().get("balance").asLong();
  }

  private String numberOf(String walletId, String token) {
    return api.get("/api/v1/wallets/" + walletId, token).json().get("walletNumber").asString();
  }

  /** Simulates the admin freeze of Step 12 (as the owner role). */
  private void setStatus(String walletId, String status) {
    owner.jdbc().update("UPDATE wallets SET status = ? WHERE id = ?::uuid", status, walletId);
  }

  private record Counts(long journals, long entries, long transfers) {}

  private Counts counts() {
    var jdbc = owner.jdbc();
    return new Counts(
        jdbc.queryForObject("SELECT count(*) FROM journal_transactions", Long.class),
        jdbc.queryForObject("SELECT count(*) FROM ledger_entries", Long.class),
        jdbc.queryForObject("SELECT count(*) FROM transfers", Long.class));
  }

  private static JsonNode withoutRequestSpecificFields(JsonNode problem) {
    var copy = (ObjectNode) problem.deepCopy();
    copy.remove("requestId");
    copy.remove("instance");
    return copy;
  }
}
