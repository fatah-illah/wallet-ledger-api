package io.github.fatahillah.walletledger.wallet;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.fatahillah.walletledger.support.ApiClient;
import io.github.fatahillah.walletledger.support.IntegrationTest;
import io.github.fatahillah.walletledger.support.OwnerDatabase;
import java.util.ArrayList;
import java.util.List;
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
import tools.jackson.databind.node.ObjectNode;

@IntegrationTest
class WalletIntegrationTest {

  private static final String WALLETS = "/api/v1/wallets";

  @LocalServerPort int port;
  @Autowired OwnerDatabase owner;

  ApiClient api;
  String aliceId;
  String alice;
  String bob;

  @BeforeEach
  void setUp() {
    api = new ApiClient(port);
    JsonNode aliceAuth = api.registerNewUser("alice-password-1");
    aliceId = aliceAuth.get("user").get("id").asString();
    alice = token(aliceAuth);
    bob = token(api.registerNewUser("bob-password-123"));
  }

  // ---- create / get / list ------------------------------------------------------------------

  @Test
  void createReturnsANewEmptyActiveWallet() {
    var created = api.post(WALLETS, "", alice);

    assertThat(created.status()).isEqualTo(201);
    JsonNode wallet = created.json();
    String id = wallet.get("id").asString();
    assertThat(created.header("Location")).isEqualTo(WALLETS + "/" + id);
    assertThat(wallet.get("walletNumber").asString()).matches("[1-9][0-9]{9}");
    assertThat(WalletNumber.isValid(wallet.get("walletNumber").asString())).isTrue();
    assertThat(wallet.get("currency").asString()).isEqualTo("IDR");
    assertThat(wallet.get("status").asString()).isEqualTo("ACTIVE");
    assertThat(wallet.get("balance").asLong()).isZero();
    assertThat(wallet.has("ledgerAccountId")).isFalse();

    var fetched = api.get(WALLETS + "/" + id, alice);
    assertThat(fetched.status()).isEqualTo(200);
    assertThat(fetched.json()).isEqualTo(wallet);
  }

  @Test
  void eachWalletIsBackedByItsOwnEmptyWalletLedgerAccount() {
    String id = api.post(WALLETS, "", alice).json().get("id").asString();

    var account =
        owner
            .jdbc()
            .queryForMap(
                """
                SELECT a.type, a.balance, a.allow_negative
                FROM wallets w JOIN ledger_accounts a ON a.id = w.ledger_account_id
                WHERE w.id = ?::uuid\
                """,
                id);
    assertThat(account)
        .containsEntry("type", "WALLET")
        .containsEntry("balance", 0L)
        .containsEntry("allow_negative", false);
  }

  @Test
  void listReturnsOnlyTheCallersWalletsInCreationOrder() {
    String first = api.post(WALLETS, "", alice).json().get("id").asString();
    String second = api.post(WALLETS, "", alice).json().get("id").asString();
    api.post(WALLETS, "", bob);

    var list = api.get(WALLETS, alice);

    assertThat(list.status()).isEqualTo(200);
    assertThat(ids(list.json())).containsExactly(first, second);
  }

  @Test
  void newUserHasAnEmptyList() {
    var list = api.get(WALLETS, alice);
    assertThat(list.status()).isEqualTo(200);
    assertThat(list.json().get("items").isEmpty()).isTrue();
  }

  // ---- limit ----------------------------------------------------------------------------------

  @Test
  void sixthWalletIsRejectedAndWritesNothing() {
    for (int i = 0; i < WalletService.MAX_WALLETS_PER_USER; i++) {
      assertThat(api.post(WALLETS, "", alice).status()).isEqualTo(201);
    }
    long accountsBefore = ledgerAccountCount();

    var sixth = api.post(WALLETS, "", alice);

    assertThat(sixth.status()).isEqualTo(422);
    assertThat(sixth.json().get("code").asString()).isEqualTo("WALLET_LIMIT_REACHED");
    assertThat(sixth.json().get("detail").asString())
        .isEqualTo("A user can have at most 5 wallets");
    assertThat(ids(api.get(WALLETS, alice).json())).hasSize(5);
    assertThat(ledgerAccountCount()).isEqualTo(accountsBefore);
    // The limit is per user.
    assertThat(api.post(WALLETS, "", bob).status()).isEqualTo(201);
  }

  @Test
  void concurrentCreatesNeverExceedTheLimit() throws Exception {
    long accountsBefore = ledgerAccountCount();
    int requests = 12;
    var start = new CountDownLatch(1);
    List<Future<Integer>> results = new ArrayList<>();
    try (ExecutorService pool = Executors.newFixedThreadPool(requests)) {
      for (int i = 0; i < requests; i++) {
        Callable<Integer> call =
            () -> {
              start.await();
              return new ApiClient(port).post(WALLETS, "", alice).status();
            };
        results.add(pool.submit(call));
      }
      start.countDown();
      List<Integer> statuses = new ArrayList<>();
      for (Future<Integer> f : results) {
        statuses.add(f.get());
      }
      assertThat(statuses).containsOnly(201, 422);
      assertThat(statuses).filteredOn(s -> s == 201).hasSize(5);
    }

    var slots =
        owner
            .jdbc()
            .queryForList(
                "SELECT slot FROM wallets WHERE owner_id = ?::uuid ORDER BY slot",
                Integer.class,
                aliceId);
    assertThat(slots).containsExactly(1, 2, 3, 4, 5);
    // Losing requests rolled back their ledger account: exactly one per wallet remains.
    assertThat(ledgerAccountCount()).isEqualTo(accountsBefore + 5);
  }

  // ---- ownership ------------------------------------------------------------------------------

  @Test
  void anotherUsersWalletIsNotFoundExactlyLikeAMissingOne() {
    String aliceWallet = api.post(WALLETS, "", alice).json().get("id").asString();

    var foreign = api.get(WALLETS + "/" + aliceWallet, bob);
    var missing = api.get(WALLETS + "/" + UUID.randomUUID(), bob);

    assertThat(foreign.status()).isEqualTo(404);
    assertThat(missing.status()).isEqualTo(404);
    assertThat(foreign.json().get("code").asString()).isEqualTo("RESOURCE_NOT_FOUND");
    assertThat(withoutRequestSpecificFields(foreign.json()))
        .isEqualTo(withoutRequestSpecificFields(missing.json()));
  }

  @Test
  void anotherUsersWalletsNeverAppearInTheList() {
    String aliceWallet = api.post(WALLETS, "", alice).json().get("id").asString();
    api.post(WALLETS, "", bob);

    assertThat(ids(api.get(WALLETS, bob).json())).doesNotContain(aliceWallet).hasSize(1);
  }

  @Test
  void adminHasNoBypassOnUserWalletEndpoints() {
    String aliceWallet = api.post(WALLETS, "", alice).json().get("id").asString();
    String admin =
        token(
            api.post(
                    "/api/v1/auth/login",
                    """
                    {"email":"%s","password":"%s"}\
                    """
                        .formatted(IntegrationTest.ADMIN_EMAIL, IntegrationTest.ADMIN_PASSWORD),
                    null)
                .json());

    assertThat(api.get(WALLETS + "/" + aliceWallet, admin).status()).isEqualTo(404);
    assertThat(ids(api.get(WALLETS, admin).json())).doesNotContain(aliceWallet);
  }

  // ---- auth / input ---------------------------------------------------------------------------

  @Test
  void everyWalletEndpointRequiresAToken() {
    assertThat(api.post(WALLETS, "", null).status()).isEqualTo(401);
    assertThat(api.get(WALLETS, null).status()).isEqualTo(401);
    assertThat(api.get(WALLETS + "/" + UUID.randomUUID(), null).status()).isEqualTo(401);
  }

  @Test
  void malformedWalletIdIsABadRequest() {
    var r = api.get(WALLETS + "/not-a-uuid", alice);
    assertThat(r.status()).isEqualTo(400);
    assertThat(r.json().get("code").asString()).isEqualTo("MALFORMED_REQUEST");
  }

  // ---- helpers --------------------------------------------------------------------------------

  private static String token(JsonNode authResponse) {
    return authResponse.get("accessToken").asString();
  }

  private static List<String> ids(JsonNode listResponse) {
    var ids = new ArrayList<String>();
    listResponse.get("items").forEach(w -> ids.add(w.get("id").asString()));
    return ids;
  }

  /** requestId differs per call and instance (if present) is the caller's own request path. */
  private static JsonNode withoutRequestSpecificFields(JsonNode problem) {
    var copy = (ObjectNode) problem.deepCopy();
    copy.remove("requestId");
    copy.remove("instance");
    return copy;
  }

  private long ledgerAccountCount() {
    Long n = owner.jdbc().queryForObject("SELECT count(*) FROM ledger_accounts", Long.class);
    return n == null ? 0 : n;
  }
}
