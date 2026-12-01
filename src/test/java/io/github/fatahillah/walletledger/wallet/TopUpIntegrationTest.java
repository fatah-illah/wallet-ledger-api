package io.github.fatahillah.walletledger.wallet;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.fatahillah.walletledger.ledger.ReconciliationService;
import io.github.fatahillah.walletledger.support.ApiClient;
import io.github.fatahillah.walletledger.support.IntegrationTest;
import io.github.fatahillah.walletledger.support.OwnerDatabase;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

@IntegrationTest
class TopUpIntegrationTest {

  @LocalServerPort int port;
  @Autowired OwnerDatabase owner;
  @Autowired ReconciliationService reconciliation;

  ApiClient api;
  String alice;
  String bob;
  String aliceWallet;

  @BeforeEach
  void setUp() {
    api = new ApiClient(port);
    alice = api.registerNewUser("alice-password-1").get("accessToken").asString();
    bob = api.registerNewUser("bob-password-123").get("accessToken").asString();
    aliceWallet = api.post("/api/v1/wallets", "", alice).json().get("id").asString();
  }

  @Test
  void topUpCreditsTheWalletFromTheClearingAccount() {
    long clearingBefore = clearingBalance();

    var r = topUp(aliceWallet, "{\"amount\":250000}", alice);

    assertThat(r.status()).isEqualTo(201);
    JsonNode body = r.json();
    assertThat(body.get("walletId").asString()).isEqualTo(aliceWallet);
    assertThat(body.get("amount").asLong()).isEqualTo(250_000);
    assertThat(body.get("balance").asLong()).isEqualTo(250_000);
    assertThat(walletBalance(aliceWallet, alice)).isEqualTo(250_000);
    assertThat(clearingBalance()).isEqualTo(clearingBefore - 250_000);

    // The journal: TOPUP, two entries, clearing -X and wallet +X, summing to 0.
    String journalId = body.get("id").asString();
    assertThat(
            owner
                .jdbc()
                .queryForObject(
                    "SELECT type FROM journal_transactions WHERE id = ?::uuid",
                    String.class,
                    journalId))
        .isEqualTo("TOPUP");
    List<Map<String, Object>> entries =
        owner
            .jdbc()
            .queryForList(
                """
                SELECT a.type, e.amount
                FROM ledger_entries e JOIN ledger_accounts a ON a.id = e.account_id
                WHERE e.journal_id = ?::uuid ORDER BY e.amount\
                """,
                journalId);
    assertThat(entries)
        .containsExactly(
            Map.of("type", "SYSTEM", "amount", -250_000L),
            Map.of("type", "WALLET", "amount", 250_000L));
  }

  @Test
  void topUpsAccumulateAndTheLedgerReconciles() {
    topUp(aliceWallet, "{\"amount\":1000}", alice);
    var second = topUp(aliceWallet, "{\"amount\":2500}", alice);

    assertThat(second.json().get("balance").asLong()).isEqualTo(3_500);
    assertThat(walletBalance(aliceWallet, alice)).isEqualTo(3_500);
    assertThat(reconciliation.run().balanced()).isTrue();
  }

  @Test
  void concurrentTopUpsToOneWalletAreAllApplied() throws Exception {
    int requests = 20;
    var start = new CountDownLatch(1);
    List<Future<Integer>> results = new ArrayList<>();
    try (ExecutorService pool = Executors.newFixedThreadPool(requests)) {
      for (int i = 0; i < requests; i++) {
        results.add(
            pool.submit(() -> {
              start.await();
              return topUp(aliceWallet, "{\"amount\":1000}", alice).status();
            }));
      }
      start.countDown();
      for (Future<Integer> f : results) {
        assertThat(f.get()).isEqualTo(201);
      }
    }
    assertThat(walletBalance(aliceWallet, alice)).isEqualTo(20_000);
    assertThat(reconciliation.run().balanced()).isTrue();
  }

  @Test
  void maximumAmountIsAcceptedAndOneMoreIsRejected() {
    assertThat(topUp(aliceWallet, "{\"amount\":50000000}", alice).status()).isEqualTo(201);
    long journalsBefore = journalCount();

    var r = topUp(aliceWallet, "{\"amount\":50000001}", alice);

    assertThat(r.status()).isEqualTo(422);
    assertThat(r.json().get("code").asString()).isEqualTo("AMOUNT_LIMIT_EXCEEDED");
    assertThat(r.json().get("detail").asString()).isEqualTo("A top-up can be at most 50000000 IDR");
    assertThat(journalCount()).isEqualTo(journalsBefore);
    assertThat(walletBalance(aliceWallet, alice)).isEqualTo(50_000_000);
  }

  @Test
  void invalidAmountsAreRejectedAndWriteNothing() {
    long journalsBefore = journalCount();

    for (String body : List.of("{\"amount\":0}", "{\"amount\":-500}", "{}")) {
      var r = topUp(aliceWallet, body, alice);
      assertThat(r.status()).as(body).isEqualTo(400);
      assertThat(r.json().get("code").asString()).as(body).isEqualTo("VALIDATION_FAILED");
    }
    // Never truncated or coerced: 100.5 is not 100, and "100" is not a number.
    for (String body :
        List.of(
            "{\"amount\":100.5}",
            "{\"amount\":\"100\"}",
            "{\"amount\":1e3}",
            "{\"amount\":99999999999999999999}",
            "not json")) {
      var r = topUp(aliceWallet, body, alice);
      assertThat(r.status()).as(body).isEqualTo(400);
      assertThat(r.json().get("code").asString()).as(body).isEqualTo("MALFORMED_REQUEST");
    }

    assertThat(journalCount()).isEqualTo(journalsBefore);
    assertThat(walletBalance(aliceWallet, alice)).isZero();
  }

  @Test
  void decimalAmountNamesTheFieldInTheError() {
    var r = topUp(aliceWallet, "{\"amount\":100.5}", alice);

    assertThat(r.status()).isEqualTo(400);
    assertThat(r.json().get("code").asString()).isEqualTo("MALFORMED_REQUEST");
    assertThat(r.json().get("detail").asString())
        .isEqualTo("Field 'amount' must be a whole number");
  }

  // ---- ownership ------------------------------------------------------------------------------

  @Test
  void anotherUserCannotTopUpMyWalletAndNothingIsWritten() {
    long journalsBefore = journalCount();
    long entriesBefore = entryCount();

    var foreign = topUp(aliceWallet, "{\"amount\":1000}", bob);
    var missing = topUp(UUID.randomUUID().toString(), "{\"amount\":1000}", bob);

    assertThat(foreign.status()).isEqualTo(404);
    assertThat(foreign.json().get("code").asString()).isEqualTo("RESOURCE_NOT_FOUND");
    assertThat(withoutRequestSpecificFields(foreign.json()))
        .isEqualTo(withoutRequestSpecificFields(missing.json()));
    assertThat(journalCount()).isEqualTo(journalsBefore);
    assertThat(entryCount()).isEqualTo(entriesBefore);
    assertThat(walletBalance(aliceWallet, alice)).isZero();
  }

  @Test
  void ownershipIsCheckedBeforeTheAmountLimit() {
    // An over-limit amount on someone else's wallet must still be a plain 404, so the limit
    // error can't be used to tell real wallet ids from random ones.
    var r = topUp(aliceWallet, "{\"amount\":50000001}", bob);
    assertThat(r.status()).isEqualTo(404);
  }

  @Test
  void topUpRequiresAToken() {
    assertThat(topUp(aliceWallet, "{\"amount\":1000}", null).status()).isEqualTo(401);
  }

  // ---- helpers --------------------------------------------------------------------------------

  private ApiClient.Response topUp(String walletId, String body, String token) {
    return api.post("/api/v1/wallets/" + walletId + "/top-ups", body, token);
  }

  private long walletBalance(String walletId, String token) {
    return api.get("/api/v1/wallets/" + walletId, token).json().get("balance").asLong();
  }

  private long clearingBalance() {
    Long n =
        owner
            .jdbc()
            .queryForObject(
                "SELECT balance FROM ledger_accounts WHERE code = 'SYS_TOPUP_CLEARING'",
                Long.class);
    return n == null ? 0 : n;
  }

  private long journalCount() {
    Long n = owner.jdbc().queryForObject("SELECT count(*) FROM journal_transactions", Long.class);
    return n == null ? 0 : n;
  }

  private long entryCount() {
    Long n = owner.jdbc().queryForObject("SELECT count(*) FROM ledger_entries", Long.class);
    return n == null ? 0 : n;
  }

  private static JsonNode withoutRequestSpecificFields(JsonNode problem) {
    var copy = (ObjectNode) problem.deepCopy();
    copy.remove("requestId");
    copy.remove("instance");
    return copy;
  }
}
