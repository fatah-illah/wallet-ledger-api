package io.github.fatahillah.walletledger.idempotency;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.fatahillah.walletledger.support.ApiClient;
import io.github.fatahillah.walletledger.support.IntegrationTest;
import io.github.fatahillah.walletledger.support.OwnerDatabase;
import io.github.fatahillah.walletledger.support.TestcontainersConfiguration;
import java.sql.Connection;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import tools.jackson.databind.JsonNode;

@IntegrationTest
class IdempotencyIntegrationTest {

  private static final String TRANSFERS = "/api/v1/transfers";

  @LocalServerPort int port;
  @Autowired OwnerDatabase owner;

  ApiClient api;
  String alice;
  String aliceId;
  String aliceWallet;
  String bob;
  String bobId;
  String bobWallet;
  String bobNumber;

  @BeforeEach
  void setUp() {
    api = new ApiClient(port);
    JsonNode a = api.registerNewUser("alice-password-1");
    alice = a.get("accessToken").asString();
    aliceId = a.get("user").get("id").asString();
    JsonNode b = api.registerNewUser("bob-password-123");
    bob = b.get("accessToken").asString();
    bobId = b.get("user").get("id").asString();
    aliceWallet = api.post("/api/v1/wallets", "", alice).json().get("id").asString();
    JsonNode bw = api.post("/api/v1/wallets", "", bob).json();
    bobWallet = bw.get("id").asString();
    bobNumber = bw.get("walletNumber").asString();
    api.post(topUpPath(aliceWallet), "{\"amount\":100000}", alice);
  }

  // ---- the header -----------------------------------------------------------------------------

  @Test
  void moneyEndpointsRequireAWellFormedKey() {
    long journals = count("journal_transactions");
    for (String key : new String[] {null, "", "has space", "x".repeat(256), "naïve"}) {
      for (var r :
          List.of(
              transfer(key, 100),
              api.postWithKey(topUpPath(aliceWallet), "{\"amount\":1}", alice, key))) {
        assertThat(r.status()).as(String.valueOf(key)).isEqualTo(400);
        assertThat(code(r)).isEqualTo("IDEMPOTENCY_KEY_INVALID");
      }
    }
    assertThat(count("journal_transactions")).isEqualTo(journals);
    assertThat(transfer("x".repeat(255), 100).status()).isEqualTo(201); // the maximum length
  }

  // ---- replay ---------------------------------------------------------------------------------

  @Test
  void aRetriedTransferRunsOnceAndReplaysTheSameResponse() {
    String key = UUID.randomUUID().toString();
    long journals = count("journal_transactions");

    var first = transfer(key, 30_000);
    var retry = transfer(key, 30_000);

    assertThat(first.status()).isEqualTo(201);
    assertThat(retry.status()).isEqualTo(201);
    assertThat(retry.json()).isEqualTo(first.json());
    assertThat(retry.header("Location")).isEqualTo(first.header("Location"));
    assertThat(first.header(IdempotentResult.REPLAYED_HEADER)).isNull();
    assertThat(retry.header(IdempotentResult.REPLAYED_HEADER)).isEqualTo("true");

    assertThat(count("journal_transactions")).isEqualTo(journals + 1);
    assertThat(balance(aliceWallet, alice)).isEqualTo(70_000);
    assertThat(balance(bobWallet, bob)).isEqualTo(30_000);
    assertThat(storedKeys(aliceId, key)).isEqualTo(1);
  }

  @Test
  void aRetriedTopUpRunsOnce() {
    String key = UUID.randomUUID().toString();

    var first = api.postWithKey(topUpPath(aliceWallet), "{\"amount\":5000}", alice, key);
    var retry = api.postWithKey(topUpPath(aliceWallet), "{\"amount\":5000}", alice, key);

    assertThat(first.status()).isEqualTo(201);
    assertThat(retry.status()).isEqualTo(201);
    assertThat(retry.json()).isEqualTo(first.json());
    assertThat(retry.header(IdempotentResult.REPLAYED_HEADER)).isEqualTo("true");
    assertThat(balance(aliceWallet, alice)).isEqualTo(105_000);
  }

  @Test
  void formattingDoesNotMatterOnlyValuesDo() {
    String key = UUID.randomUUID().toString();
    var first = transfer(key, 1_000);
    // Same values, different field order and whitespace.
    String reformatted =
        "{ \"amount\" : 1000,\n \"toWalletNumber\":\"%s\", \"fromWalletId\" : \"%s\" }"
            .formatted(bobNumber, aliceWallet);

    var retry = api.postWithKey(TRANSFERS, reformatted, alice, key);

    assertThat(retry.status()).isEqualTo(201);
    assertThat(retry.header(IdempotentResult.REPLAYED_HEADER)).isEqualTo("true");
    assertThat(retry.json().get("id")).isEqualTo(first.json().get("id"));
  }

  // ---- misuse ---------------------------------------------------------------------------------

  @Test
  void sameKeyWithADifferentRequestIsRejected() {
    String key = UUID.randomUUID().toString();
    transfer(key, 1_000);
    long journals = count("journal_transactions");

    var changedAmount = transfer(key, 2_000);
    var otherEndpoint = api.postWithKey(topUpPath(aliceWallet), "{\"amount\":1000}", alice, key);

    for (var r : List.of(changedAmount, otherEndpoint)) {
      assertThat(r.status()).isEqualTo(422);
      assertThat(code(r)).isEqualTo("IDEMPOTENCY_KEY_REUSED");
    }
    assertThat(count("journal_transactions")).isEqualTo(journals);
    assertThat(balance(aliceWallet, alice)).isEqualTo(99_000);
  }

  @Test
  void keysAreScopedPerUser() {
    String key = UUID.randomUUID().toString();
    transfer(key, 1_000);

    // Bob happens to pick the same key string for his own request: a new, independent request.
    var bobs = api.postWithKey(topUpPath(bobWallet), "{\"amount\":500}", bob, key);

    assertThat(bobs.status()).isEqualTo(201);
    assertThat(bobs.header(IdempotentResult.REPLAYED_HEADER)).isNull();
    assertThat(storedKeys(bobId, key)).isEqualTo(1);
  }

  // ---- what is (not) remembered ---------------------------------------------------------------

  @Test
  void aFailedRequestIsNotRememberedAndTheKeyCanBeRetried() {
    String key = UUID.randomUUID().toString();

    var failed = transfer(key, 150_000);
    assertThat(failed.status()).isEqualTo(422);
    assertThat(code(failed)).isEqualTo("INSUFFICIENT_FUNDS");
    assertThat(storedKeys(aliceId, key)).isZero();

    api.post(topUpPath(aliceWallet), "{\"amount\":50000}", alice);
    var retried = transfer(key, 150_000);

    assertThat(retried.status()).isEqualTo(201);
    assertThat(retried.header(IdempotentResult.REPLAYED_HEADER)).isNull();
    assertThat(balance(aliceWallet, alice)).isZero();
  }

  @Test
  void anotherUsersWalletWritesNoIdempotencyRowAndNoLedgerEntries() {
    String key = UUID.randomUUID().toString();
    long journals = count("journal_transactions");
    long entries = count("ledger_entries");

    var r = api.postWithKey(topUpPath(aliceWallet), "{\"amount\":1000}", bob, key);

    assertThat(r.status()).isEqualTo(404);
    assertThat(storedKeys(bobId, key)).isZero();
    assertThat(count("journal_transactions")).isEqualTo(journals);
    assertThat(count("ledger_entries")).isEqualTo(entries);
  }

  @Test
  void anExpiredKeyExecutesAgain() {
    String key = UUID.randomUUID().toString();
    String firstId = transfer(key, 1_000).json().get("id").asString();
    // Age the stored key past its 24h TTL (as the owner; the app role can't UPDATE this table).
    owner
        .jdbc()
        .update(
            """
            UPDATE idempotency_keys
            SET created_at = now() - interval '2 days', expires_at = now() - interval '1 day'
            WHERE user_id = ?::uuid AND idempotency_key = ?\
            """,
            aliceId,
            key);

    var again = transfer(key, 1_000);

    assertThat(again.status()).isEqualTo(201);
    assertThat(again.header(IdempotentResult.REPLAYED_HEADER)).isNull();
    assertThat(again.json().get("id").asString()).isNotEqualTo(firstId);
    assertThat(balance(aliceWallet, alice)).isEqualTo(98_000);
    assertThat(storedKeys(aliceId, key)).isEqualTo(1); // the expired row was replaced
  }

  @Test
  void storedKeysExpireAfter24Hours() {
    String key = UUID.randomUUID().toString();
    transfer(key, 1);
    Long seconds =
        owner
            .jdbc()
            .queryForObject(
                """
                SELECT extract(epoch FROM expires_at - created_at)::bigint FROM idempotency_keys
                WHERE user_id = ?::uuid AND idempotency_key = ?\
                """,
                Long.class,
                aliceId,
                key);
    assertThat(seconds).isEqualTo(Duration.ofHours(24).toSeconds());
  }

  // ---- concurrency ----------------------------------------------------------------------------

  /**
   * A real request held in flight (no hooks): the test, as the owner, row-locks Alice's ledger
   * account, so her transfer blocks inside PostgreSQL while holding its idempotency lock. A retry
   * with the same key must get 409 at once; after the lock is released the first request completes,
   * and a further retry replays it.
   */
  @Test
  void aRetryWhileTheFirstRequestIsStillRunningGets409() throws Exception {
    String key = UUID.randomUUID().toString();
    UUID aliceAccount =
        owner
            .jdbc()
            .queryForObject(
                "SELECT ledger_account_id FROM wallets WHERE id = ?::uuid",
                UUID.class,
                aliceWallet);

    try (ExecutorService pool = Executors.newFixedThreadPool(2);
        Connection blocker = owner.jdbc().getDataSource().getConnection()) {
      blocker.setAutoCommit(false);
      try (var lock =
          blocker.prepareStatement("SELECT 1 FROM ledger_accounts WHERE id = ? FOR UPDATE")) {
        lock.setObject(1, aliceAccount);
        lock.executeQuery().close();
      }

      Future<ApiClient.Response> first = pool.submit(() -> transfer(key, 10_000));
      awaitAppBackendWaitingOnALock();

      // Bounded: without the idempotency lock the retry would block on the same row lock instead.
      var retry = pool.submit(() -> transfer(key, 10_000)).get(5, TimeUnit.SECONDS);
      assertThat(retry.status()).isEqualTo(409);
      assertThat(code(retry)).isEqualTo("IDEMPOTENCY_KEY_IN_USE");

      blocker.commit();
      var completed = first.get();
      assertThat(completed.status()).isEqualTo(201);

      var later = transfer(key, 10_000);
      assertThat(later.status()).isEqualTo(201);
      assertThat(later.header(IdempotentResult.REPLAYED_HEADER)).isEqualTo("true");
      assertThat(later.json().get("id")).isEqualTo(completed.json().get("id"));
    }
    assertThat(balance(aliceWallet, alice)).isEqualTo(90_000);
  }

  /** Ten identical requests at the same instant: money moves once, nobody gets a 500. */
  @Test
  void concurrentRetriesWithTheSameKeyMoveMoneyOnce() throws Exception {
    String key = UUID.randomUUID().toString();
    long transfersBefore = count("transfers");

    List<ApiClient.Response> responses = new ArrayList<>();
    var start = new CountDownLatch(1);
    try (ExecutorService pool = Executors.newFixedThreadPool(10)) {
      List<Future<ApiClient.Response>> futures = new ArrayList<>();
      for (int i = 0; i < 10; i++) {
        futures.add(
            pool.submit(() -> {
              start.await();
              return transfer(key, 7_000);
            }));
      }
      start.countDown();
      for (var f : futures) {
        responses.add(f.get());
      }
    }

    assertThat(responses).allSatisfy(r -> assertThat(r.status()).as(r.body()).isIn(201, 409));
    var successes = responses.stream().filter(r -> r.status() == 201).toList();
    assertThat(successes).isNotEmpty();
    assertThat(successes.stream().map(r -> r.json().get("id").asString()).distinct()).hasSize(1);
    assertThat(responses)
        .filteredOn(r -> r.status() == 409)
        .allSatisfy(r -> assertThat(code(r)).isEqualTo("IDEMPOTENCY_KEY_IN_USE"));

    assertThat(count("transfers")).isEqualTo(transfersBefore + 1);
    assertThat(balance(aliceWallet, alice)).isEqualTo(93_000);
    assertThat(storedKeys(aliceId, key)).isEqualTo(1);
  }

  // ---- helpers --------------------------------------------------------------------------------

  private ApiClient.Response transfer(@Nullable String key, long amount) {
    String body =
        "{\"fromWalletId\":\"%s\",\"toWalletNumber\":\"%s\",\"amount\":%d}"
            .formatted(aliceWallet, bobNumber, amount);
    return api.postWithKey(TRANSFERS, body, alice, key);
  }

  private static String topUpPath(String walletId) {
    return "/api/v1/wallets/" + walletId + "/top-ups";
  }

  private long balance(String walletId, String token) {
    return api.get("/api/v1/wallets/" + walletId, token).json().get("balance").asLong();
  }

  private long storedKeys(String userId, String key) {
    Long n =
        owner
            .jdbc()
            .queryForObject(
                "SELECT count(*) FROM idempotency_keys WHERE user_id = ?::uuid AND idempotency_key = ?",
                Long.class,
                userId,
                key);
    return n == null ? 0 : n;
  }

  private long count(String table) {
    Long n = owner.jdbc().queryForObject("SELECT count(*) FROM " + table, Long.class);
    return n == null ? 0 : n;
  }

  /** Polls until an app-role backend is waiting on a lock (the blocked first request), max 10 s. */
  private void awaitAppBackendWaitingOnALock() throws InterruptedException {
    Instant deadline = Instant.now().plusSeconds(10);
    while (Instant.now().isBefore(deadline)) {
      Long waiting =
          owner
              .jdbc()
              .queryForObject(
                  """
                  SELECT count(*) FROM pg_stat_activity
                  WHERE usename = ? AND wait_event_type = 'Lock'\
                  """,
                  Long.class,
                  TestcontainersConfiguration.APP_DB_USER);
      if (waiting != null && waiting > 0) {
        return;
      }
      Thread.sleep(20);
    }
    throw new AssertionError("the first request never started waiting on the row lock");
  }

  private static String code(ApiClient.Response r) {
    return r.json().get("code").asString();
  }
}
