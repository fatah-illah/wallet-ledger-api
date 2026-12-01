package io.github.fatahillah.walletledger.wallet;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.fatahillah.walletledger.support.ApiClient;
import io.github.fatahillah.walletledger.support.IntegrationTest;
import io.github.fatahillah.walletledger.support.OwnerDatabase;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import tools.jackson.databind.JsonNode;

@IntegrationTest
class WalletFreezeIntegrationTest {

  @LocalServerPort int port;
  @Autowired OwnerDatabase owner;

  ApiClient api;
  String admin;
  String adminId;
  String alice;
  String aliceWallet;
  String aliceNumber;
  String bob;
  String bobWallet;
  String bobNumber;

  @BeforeEach
  void setUp() {
    api = new ApiClient(port);
    admin = api.loginAsAdmin();
    adminId = api.get("/api/v1/me", admin).json().get("id").asString();
    alice = api.registerNewUser("alice-password-1").get("accessToken").asString();
    bob = api.registerNewUser("bob-password-123").get("accessToken").asString();
    JsonNode a = api.post("/api/v1/wallets", "", alice).json();
    aliceWallet = a.get("id").asString();
    aliceNumber = a.get("walletNumber").asString();
    JsonNode b = api.post("/api/v1/wallets", "", bob).json();
    bobWallet = b.get("id").asString();
    bobNumber = b.get("walletNumber").asString();
    assertThat(topUp(aliceWallet, alice, 10_000).status()).isEqualTo(201);
  }

  // ---- freeze / unfreeze ----------------------------------------------------------------------

  @Test
  void adminFreezesAWalletAndTheChangeIsAudited() {
    var r = freeze(aliceWallet, "Suspicious activity reported", admin);

    assertThat(r.status()).isEqualTo(200);
    JsonNode w = r.json();
    assertThat(w.get("id").asString()).isEqualTo(aliceWallet);
    assertThat(w.get("walletNumber").asString()).isEqualTo(aliceNumber);
    assertThat(w.get("status").asString()).isEqualTo("FROZEN");
    assertThat(w.get("balance").asLong()).isEqualTo(10_000);
    assertThat(w.get("changed").asBoolean()).isTrue();

    // The owner sees the status but keeps their money.
    JsonNode own = api.get("/api/v1/wallets/" + aliceWallet, alice).json();
    assertThat(own.get("status").asString()).isEqualTo("FROZEN");
    assertThat(own.get("balance").asLong()).isEqualTo(10_000);

    assertThat(events(aliceWallet))
        .containsExactly(
            Map.of(
                "status", "FROZEN",
                "changed_by", adminId,
                "reason", "Suspicious activity reported"));
  }

  @Test
  void freezingTwiceIsIdempotentAndUnfreezeRestoresTheWallet() {
    assertThat(freeze(aliceWallet, "First", admin).json().get("changed").asBoolean()).isTrue();
    var again = freeze(aliceWallet, "Second", admin);
    assertThat(again.status()).isEqualTo(200);
    assertThat(again.json().get("status").asString()).isEqualTo("FROZEN");
    assertThat(again.json().get("changed").asBoolean()).isFalse();

    var unfrozen = unfreeze(aliceWallet, "Cleared after review", admin);
    assertThat(unfrozen.json().get("status").asString()).isEqualTo("ACTIVE");
    assertThat(unfrozen.json().get("changed").asBoolean()).isTrue();

    // Only real changes are recorded: FROZEN then ACTIVE (not the no-op second freeze).
    assertThat(events(aliceWallet))
        .extracting(e -> e.get("status") + ":" + e.get("reason"))
        .containsExactly("FROZEN:First", "ACTIVE:Cleared after review");
  }

  // ---- what a frozen wallet can't do ----------------------------------------------------------

  @Test
  void frozenWalletCannotSendReceiveOrBeToppedUpAndNothingIsWritten() {
    freeze(aliceWallet, "Investigation", admin);
    long journalsBefore = count("journal_transactions");

    var send = transfer(alice, aliceWallet, bobNumber, 100);
    assertThat(send.status()).isEqualTo(422);
    assertThat(code(send)).isEqualTo("WALLET_FROZEN");

    topUp(bobWallet, bob, 500);
    var receive = transfer(bob, bobWallet, aliceNumber, 100);
    assertThat(receive.status()).isEqualTo(422);
    assertThat(code(receive)).isEqualTo("WALLET_FROZEN");
    assertThat(receive.json().get("detail").asString())
        .isEqualTo("The destination wallet cannot receive transfers");

    var topUp = topUp(aliceWallet, alice, 100);
    assertThat(topUp.status()).isEqualTo(422);
    assertThat(code(topUp)).isEqualTo("WALLET_FROZEN");
    assertThat(topUp.json().get("detail").asString())
        .isEqualTo("Your wallet is frozen and cannot receive top-ups");

    assertThat(count("journal_transactions")).isEqualTo(journalsBefore + 1); // only bob's top-up
    assertThat(balance(aliceWallet, alice)).isEqualTo(10_000);

    // After unfreezing, everything works again.
    unfreeze(aliceWallet, "Done", admin);
    assertThat(transfer(alice, aliceWallet, bobNumber, 100).status()).isEqualTo(201);
    assertThat(transfer(bob, bobWallet, aliceNumber, 100).status()).isEqualTo(201);
    assertThat(topUp(aliceWallet, alice, 100).status()).isEqualTo(201);
  }

  /**
   * A freeze racing with a burst of transfers: each transfer either completes before the freeze
   * (201) or sees it (422 WALLET_FROZEN). Nothing deadlocks or fails in between, and every transfer
   * after the freeze has returned is rejected.
   */
  @Test
  void freezeRacingWithTransfersIsCleanlySerialized() throws Exception {
    List<Callable<ApiClient.Response>> calls = new ArrayList<>();
    for (int i = 0; i < 30; i++) {
      calls.add(() -> transfer(alice, aliceWallet, bobNumber, 100));
      if (i == 15) {
        calls.add(() -> freeze(aliceWallet, "Mid-burst freeze", admin));
      }
    }

    List<ApiClient.Response> responses = runAtOnce(calls);

    long sent = 0;
    for (ApiClient.Response r : responses) {
      if (r.json().has("changed")) {
        assertThat(r.status()).isEqualTo(200); // the freeze itself
        continue;
      }
      assertThat(r.status()).as(r.body()).isIn(201, 422);
      if (r.status() == 201) {
        sent += 100;
      } else {
        assertThat(code(r)).isEqualTo("WALLET_FROZEN");
      }
    }
    assertThat(balance(aliceWallet, alice)).isEqualTo(10_000 - sent);
    assertThat(balance(bobWallet, bob)).isEqualTo(sent);
    assertThat(transfer(alice, aliceWallet, bobNumber, 100).status()).isEqualTo(422);
    JsonNode report = api.get("/api/v1/admin/reconciliation", admin).json();
    assertThat(report.get("balanced").asBoolean()).isTrue();
  }

  // ---- who may do it --------------------------------------------------------------------------

  @Test
  void regularUsersAreForbiddenEvenOnTheirOwnWallet() {
    var f = freeze(aliceWallet, "Self-freeze", alice);
    var u = unfreeze(aliceWallet, "Self-unfreeze", alice);

    assertThat(f.status()).isEqualTo(403);
    assertThat(code(f)).isEqualTo("FORBIDDEN");
    assertThat(u.status()).isEqualTo(403);
    assertThat(events(aliceWallet)).isEmpty();
    assertThat(api.get("/api/v1/wallets/" + aliceWallet, alice).json().get("status").asString())
        .isEqualTo("ACTIVE");
  }

  @Test
  void anonymousCallersAreUnauthorized() {
    assertThat(freeze(aliceWallet, "x", null).status()).isEqualTo(401);
  }

  @Test
  void unknownWalletIsNotFound() {
    var r = freeze(UUID.randomUUID().toString(), "No such wallet", admin);
    assertThat(r.status()).isEqualTo(404);
    assertThat(code(r)).isEqualTo("RESOURCE_NOT_FOUND");
  }

  @Test
  void aReasonIsRequired() {
    String path = "/api/v1/admin/wallets/" + aliceWallet + "/freeze";
    for (String body :
        List.of("{}", "{\"reason\":\"   \"}", "{\"reason\":\"" + "x".repeat(201) + "\"}")) {
      var r = api.post(path, body, admin);
      assertThat(r.status()).as(body).isEqualTo(400);
      assertThat(code(r)).isEqualTo("VALIDATION_FAILED");
    }
    var number = api.post(path, "{\"reason\":42}", admin);
    assertThat(number.status()).isEqualTo(400);
    assertThat(number.json().get("detail").asString()).isEqualTo("Field 'reason' must be a string");
    assertThat(events(aliceWallet)).isEmpty();
  }

  // ---- helpers --------------------------------------------------------------------------------

  private ApiClient.Response freeze(String walletId, String reason, String token) {
    return api.post(
        "/api/v1/admin/wallets/" + walletId + "/freeze", "{\"reason\":\"" + reason + "\"}", token);
  }

  private ApiClient.Response unfreeze(String walletId, String reason, String token) {
    return api.post(
        "/api/v1/admin/wallets/" + walletId + "/unfreeze",
        "{\"reason\":\"" + reason + "\"}",
        token);
  }

  private ApiClient.Response topUp(String walletId, String token, long amount) {
    return api.post(
        "/api/v1/wallets/" + walletId + "/top-ups", "{\"amount\":" + amount + "}", token);
  }

  private ApiClient.Response transfer(String token, String from, String toNumber, long amount) {
    return api.post(
        "/api/v1/transfers",
        "{\"fromWalletId\":\"%s\",\"toWalletNumber\":\"%s\",\"amount\":%d}"
            .formatted(from, toNumber, amount),
        token);
  }

  private long balance(String walletId, String token) {
    return api.get("/api/v1/wallets/" + walletId, token).json().get("balance").asLong();
  }

  private List<Map<String, Object>> events(String walletId) {
    return owner
        .jdbc()
        .queryForList(
            """
            SELECT status, changed_by::text AS changed_by, reason
            FROM wallet_status_events WHERE wallet_id = ?::uuid ORDER BY created_at, id\
            """,
            walletId);
  }

  private long count(String table) {
    Long n = owner.jdbc().queryForObject("SELECT count(*) FROM " + table, Long.class);
    return n == null ? 0 : n;
  }

  private static String code(ApiClient.Response r) {
    return r.json().get("code").asString();
  }

  private static List<ApiClient.Response> runAtOnce(List<Callable<ApiClient.Response>> calls)
      throws Exception {
    var start = new CountDownLatch(1);
    List<Future<ApiClient.Response>> futures = new ArrayList<>();
    try (ExecutorService pool = Executors.newFixedThreadPool(calls.size())) {
      for (Callable<ApiClient.Response> call : calls) {
        futures.add(
            pool.submit(() -> {
              start.await();
              return call.call();
            }));
      }
      start.countDown();
      List<ApiClient.Response> responses = new ArrayList<>();
      for (Future<ApiClient.Response> f : futures) {
        responses.add(f.get());
      }
      return responses;
    }
  }
}
