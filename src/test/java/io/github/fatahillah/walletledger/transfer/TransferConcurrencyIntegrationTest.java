package io.github.fatahillah.walletledger.transfer;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.fatahillah.walletledger.support.ApiClient;
import io.github.fatahillah.walletledger.support.IntegrationTest;
import io.github.fatahillah.walletledger.support.OwnerDatabase;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import tools.jackson.databind.JsonNode;

/**
 * Many requests at the same instant, through real HTTP and the real connection pool. A deadlock
 * would surface as a 500 (PostgreSQL aborts one of the transactions), a lost update as balances
 * that don't match the successful responses, and a double spend as a negative balance. After each
 * run the ledger must reconcile.
 */
@IntegrationTest
class TransferConcurrencyIntegrationTest {

  @LocalServerPort int port;
  @Autowired OwnerDatabase owner;

  ApiClient api;

  @BeforeEach
  void setUp() {
    api = new ApiClient(port);
  }

  /** 50 transfers at once, half A→B and half B→A, more than either side can always cover. */
  @RepeatedTest(3)
  void fiftyParallelTransfersBetweenTwoWalletsInBothDirections() throws Exception {
    Party a = party(10_000);
    Party b = party(10_000);
    long deadlocksBefore = deadlocks();

    List<Planned> plan = new ArrayList<>();
    for (int i = 0; i < 50; i++) {
      long amount = 1_000 + (i % 5) * 250L; // 1,000 .. 2,000
      plan.add(i % 2 == 0 ? new Planned(a, b, amount) : new Planned(b, a, amount));
    }

    List<ApiClient.Response> responses = runAtOnce(plan.stream().map(this::send).toList());

    Map<Party, Long> expected = new HashMap<>(Map.of(a, 10_000L, b, 10_000L));
    int succeeded = applySuccessful(plan, responses, expected);

    assertThat(succeeded).as("some transfers succeed").isPositive();
    assertBalances(expected);
    assertThat(balance(a) + balance(b)).isEqualTo(20_000);
    assertThat(transferCount(a, b)).isEqualTo(succeeded);
    assertThat(transferEventCount(a, b)).as("one outbox event per transfer").isEqualTo(succeeded);
    assertNoDeadlocksSince(deadlocksBefore);
    assertLedgerReconciles();
  }

  /** The classic double spend: 20 concurrent sends of 1,000 from a wallet holding 5,000. */
  @Test
  void concurrentSpendingNeverOverdrawsAWallet() throws Exception {
    Party a = party(5_000);
    Party b = party(0);

    List<Planned> plan = new ArrayList<>();
    for (int i = 0; i < 20; i++) {
      plan.add(new Planned(a, b, 1_000));
    }
    List<ApiClient.Response> responses = runAtOnce(plan.stream().map(this::send).toList());

    long ok = responses.stream().filter(r -> r.status() == 201).count();
    assertThat(ok).isEqualTo(5);
    assertThat(responses)
        .filteredOn(r -> r.status() != 201)
        .allSatisfy(r -> assertThat(code(r)).isEqualTo("INSUFFICIENT_FUNDS"));
    assertThat(balance(a)).isZero();
    assertThat(balance(b)).isEqualTo(5_000);
    assertLedgerReconciles();
  }

  /**
   * A ring A→B→C→A plus top-ups to all three at the same time. Every transfer locks two wallets and
   * two ledger accounts, every top-up locks a ledger account and the shared clearing account; with
   * one global lock order none of these can wait on each other in a cycle.
   */
  @Test
  void ringOfTransfersWithConcurrentTopUps() throws Exception {
    Party a = party(5_000);
    Party b = party(5_000);
    Party c = party(5_000);
    Party[] ring = {a, b, c};
    long deadlocksBefore = deadlocks();

    List<Planned> transfers = new ArrayList<>();
    for (int i = 0; i < 60; i++) {
      transfers.add(new Planned(ring[i % 3], ring[(i + 1) % 3], 500 + (i % 4) * 100L));
    }
    List<Callable<ApiClient.Response>> calls =
        new ArrayList<>(transfers.stream().map(this::send).toList());
    for (int i = 0; i < 15; i++) {
      Party target = ring[i % 3];
      calls.add(() -> api.post(topUpPath(target), "{\"amount\":200}", target.token()));
    }

    List<ApiClient.Response> responses = runAtOnce(calls);

    List<ApiClient.Response> topUps = responses.subList(transfers.size(), responses.size());
    assertThat(topUps).allSatisfy(r -> assertThat(r.status()).isEqualTo(201));

    Map<Party, Long> expected = new HashMap<>(Map.of(a, 5_000L + 1_000, b, 6_000L, c, 6_000L));
    applySuccessful(transfers, responses.subList(0, transfers.size()), expected);
    assertBalances(expected);
    assertThat(balance(a) + balance(b) + balance(c)).isEqualTo(15_000 + 15 * 200);
    assertNoDeadlocksSince(deadlocksBefore);
    assertLedgerReconciles();
  }

  // ---- helpers --------------------------------------------------------------------------------

  private record Party(String token, String walletId, String walletNumber) {}

  private record Planned(Party from, Party to, long amount) {}

  private Party party(long initialBalance) {
    String token = api.registerNewUser("concurrency-pw-1").get("accessToken").asString();
    JsonNode wallet = api.post("/api/v1/wallets", "", token).json();
    var party =
        new Party(token, wallet.get("id").asString(), wallet.get("walletNumber").asString());
    if (initialBalance > 0) {
      api.post(topUpPath(party), "{\"amount\":" + initialBalance + "}", token);
    }
    return party;
  }

  private Callable<ApiClient.Response> send(Planned t) {
    String body =
        "{\"fromWalletId\":\"%s\",\"toWalletNumber\":\"%s\",\"amount\":%d}"
            .formatted(t.from().walletId(), t.to().walletNumber(), t.amount());
    return () -> api.post("/api/v1/transfers", body, t.from().token());
  }

  /** Starts every call at the same moment (one thread each) and returns responses in order. */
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

  /**
   * Every response must be a success or a clean INSUFFICIENT_FUNDS (never a 500 from a deadlock or
   * serialization failure). Applies the successful ones to {@code expected}; returns their count.
   */
  private static int applySuccessful(
      List<Planned> plan, List<ApiClient.Response> responses, Map<Party, Long> expected) {
    int succeeded = 0;
    for (int i = 0; i < plan.size(); i++) {
      ApiClient.Response r = responses.get(i);
      Planned t = plan.get(i);
      if (r.status() == 201) {
        succeeded++;
        expected.merge(t.from(), -t.amount(), Long::sum);
        expected.merge(t.to(), t.amount(), Long::sum);
      } else {
        assertThat(r.status()).as(r.body()).isEqualTo(422);
        assertThat(code(r)).isEqualTo("INSUFFICIENT_FUNDS");
      }
    }
    return succeeded;
  }

  private void assertBalances(Map<Party, Long> expected) {
    expected.forEach((party, amount) -> {
      assertThat(balance(party)).as(party.walletNumber()).isEqualTo(amount);
      assertThat(balance(party)).as("never negative").isNotNegative();
    });
  }

  private void assertLedgerReconciles() {
    JsonNode report = api.get("/api/v1/admin/reconciliation", api.loginAsAdmin()).json();
    assertThat(report.get("balanced").asBoolean()).as(report.toString()).isTrue();
  }

  /**
   * PostgreSQL's own deadlock counter for this database. Secondary evidence only: statistics are
   * flushed asynchronously, so this can under-count but never over-count; the primary evidence is
   * that no request failed with a 500.
   */
  private long deadlocks() {
    Long n =
        owner
            .jdbc()
            .queryForObject(
                "SELECT deadlocks FROM pg_stat_database WHERE datname = current_database()",
                Long.class);
    return n == null ? 0 : n;
  }

  private void assertNoDeadlocksSince(long before) {
    assertThat(deadlocks()).as("pg_stat_database.deadlocks").isEqualTo(before);
  }

  private long balance(Party p) {
    return api.get("/api/v1/wallets/" + p.walletId(), p.token()).json().get("balance").asLong();
  }

  private long transferCount(Party x, Party y) {
    Long n =
        owner
            .jdbc()
            .queryForObject(
                """
                SELECT count(*) FROM transfers
                WHERE (from_wallet_id, to_wallet_id) IN ((?::uuid, ?::uuid), (?::uuid, ?::uuid))\
                """,
                Long.class,
                x.walletId(),
                y.walletId(),
                y.walletId(),
                x.walletId());
    return n == null ? 0 : n;
  }

  /** TransferCompleted outbox rows between the two wallets, in either direction. */
  private long transferEventCount(Party x, Party y) {
    Long n =
        owner
            .jdbc()
            .queryForObject(
                """
                SELECT count(*) FROM outbox_events
                WHERE event_type = 'TransferCompleted'
                  AND (value -> 'payload' ->> 'fromWalletId', value -> 'payload' ->> 'toWalletId')
                      IN ((?, ?), (?, ?))\
                """,
                Long.class,
                x.walletId(),
                y.walletId(),
                y.walletId(),
                x.walletId());
    return n == null ? 0 : n;
  }

  private static String topUpPath(Party p) {
    return "/api/v1/wallets/" + p.walletId() + "/top-ups";
  }

  private static String code(ApiClient.Response r) {
    return r.json().get("code").asString();
  }
}
