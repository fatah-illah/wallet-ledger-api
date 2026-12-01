package io.github.fatahillah.walletledger.history;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.fatahillah.walletledger.support.ApiClient;
import io.github.fatahillah.walletledger.support.IntegrationTest;
import io.github.fatahillah.walletledger.support.OwnerDatabase;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

@IntegrationTest
class TransactionHistoryIntegrationTest {

  @LocalServerPort int port;
  @Autowired OwnerDatabase owner;

  ApiClient api;
  String alice;
  String aliceWallet;
  String aliceNumber;
  String bob;
  String bobWallet;
  String bobNumber;

  @BeforeEach
  void setUp() {
    api = new ApiClient(port);
    alice = api.registerNewUser("alice-password-1").get("accessToken").asString();
    bob = api.registerNewUser("bob-password-123").get("accessToken").asString();
    JsonNode a = api.post("/api/v1/wallets", "", alice).json();
    aliceWallet = a.get("id").asString();
    aliceNumber = a.get("walletNumber").asString();
    JsonNode b = api.post("/api/v1/wallets", "", bob).json();
    bobWallet = b.get("id").asString();
    bobNumber = b.get("walletNumber").asString();
  }

  // ---- content --------------------------------------------------------------------------------

  @Test
  void historyShowsEachMovementFromTheOwnersSideNewestFirst() {
    String topUpId = topUp(aliceWallet, alice, 100_000);
    String outId = transfer(alice, aliceWallet, bobNumber, 30_000, "Lunch");
    String inId = transfer(bob, bobWallet, aliceNumber, 5_000, null);

    JsonNode items = page(alice, aliceWallet, "").get("items");

    assertThat(ids(items)).containsExactly(inId, outId, topUpId);
    assertItem(items.get(0), "TRANSFER_IN", 5_000, bobNumber, null);
    assertItem(items.get(1), "TRANSFER_OUT", -30_000, bobNumber, "Lunch");
    assertItem(items.get(2), "TOPUP", 100_000, null, null);
    // Signed amounts add up to the balance.
    long sum = 0;
    for (JsonNode item : items) {
      sum += item.get("amount").asLong();
    }
    assertThat(sum).isEqualTo(balance(aliceWallet, alice)).isEqualTo(75_000);

    // Bob's side of the same transfers, mirrored.
    JsonNode bobs = page(bob, bobWallet, "").get("items");
    assertThat(ids(bobs)).containsExactly(inId, outId);
    assertItem(bobs.get(0), "TRANSFER_OUT", -5_000, aliceNumber, null);
    assertItem(bobs.get(1), "TRANSFER_IN", 30_000, aliceNumber, "Lunch");
    assertThat(page(bob, bobWallet, "").toString()).doesNotContain(aliceWallet);
  }

  @Test
  void anEmptyWalletHasAnEmptyLastPage() {
    JsonNode p = page(alice, aliceWallet, "");
    assertThat(p.get("items").isEmpty()).isTrue();
    assertThat(p.get("nextCursor").isNull()).isTrue();
  }

  // ---- pagination -----------------------------------------------------------------------------

  @Test
  void pagesAreContiguousWithNoDuplicatesOrGaps() {
    for (int i = 1; i <= 25; i++) {
      topUp(aliceWallet, alice, i);
    }
    List<String> all = ids(page(alice, aliceWallet, "?limit=100").get("items"));
    assertThat(all).hasSize(25);

    List<JsonNode> pages = walk(alice, aliceWallet, "limit=10", null);

    assertThat(pages).hasSize(3);
    assertThat(pages.stream().map(p -> p.get("items").size())).containsExactly(10, 10, 5);
    assertThat(pages.getLast().get("nextCursor").isNull()).isTrue();
    assertThat(concatIds(pages)).isEqualTo(all);
    assertNewestFirst(pages);
  }

  @Test
  void defaultPageSizeIs20() {
    for (int i = 1; i <= 21; i++) {
      topUp(aliceWallet, alice, i);
    }
    JsonNode first = page(alice, aliceWallet, "");
    assertThat(first.get("items").size()).isEqualTo(20);
    assertThat(first.get("nextCursor").isNull()).isFalse();
  }

  /**
   * The step's main check: page through history while new transfers keep arriving in the
   * background. No item repeats and the order is strictly newest-first. Every item that existed
   * before the walk appears exactly once, as one contiguous block at the end. New items can only
   * show up on the first page (if they commit before it is served); after that they are newer than
   * the cursor, so they never shift or repeat a later page. They are picked up by the next walk
   * from the top.
   */
  @Test
  void pagingWhileNewTransfersArriveHasNoDuplicatesOrGaps() throws Exception {
    topUp(aliceWallet, alice, 1_000_000);
    for (int i = 0; i < 30; i++) {
      transfer(alice, aliceWallet, bobNumber, 100 + i, null);
    }
    List<String> snapshot = ids(page(alice, aliceWallet, "?limit=100").get("items"));
    assertThat(snapshot).hasSize(31);

    var stop = new AtomicBoolean();
    int newTransfers;
    List<String> walked;
    topUp(bobWallet, bob, 1_000_000);
    try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
      Future<Integer> out =
          pool.submit(() -> keepTransferring(alice, aliceWallet, bobNumber, stop));
      Future<Integer> in = pool.submit(() -> keepTransferring(bob, bobWallet, aliceNumber, stop));

      List<JsonNode> pages = walk(alice, aliceWallet, "limit=7", () -> sleepMillis(30));

      stop.set(true);
      newTransfers = out.get() + in.get();
      walked = concatIds(pages); // asserts no duplicates
      assertNewestFirst(pages);
    }

    // Every pre-existing item exactly once, contiguous and in order, at the end of the walk.
    assertThat(walked).endsWith(snapshot.toArray(String[]::new));
    // Anything before that block is new and can only have come from the first page.
    assertThat(walked.size() - snapshot.size()).isLessThanOrEqualTo(7);

    assertThat(newTransfers).as("transfers really arrived during the walk").isPositive();
    List<String> after = ids(page(alice, aliceWallet, "?limit=100").get("items"));
    assertThat(after).hasSize(31 + newTransfers).doesNotHaveDuplicates();
    assertThat(after).endsWith(walked.toArray(String[]::new));
    assertThat(after.size())
        .as("items that arrived after page 1 were not slipped into later pages")
        .isGreaterThan(walked.size());
  }

  // ---- filters --------------------------------------------------------------------------------

  @Test
  void typeFilterSelectsOneKind() {
    String topUpId = topUp(aliceWallet, alice, 50_000);
    String outId = transfer(alice, aliceWallet, bobNumber, 1_000, null);
    topUp(bobWallet, bob, 50_000);
    String inId = transfer(bob, bobWallet, aliceNumber, 2_000, null);

    assertThat(ids(page(alice, aliceWallet, "?type=TOPUP").get("items"))).containsExactly(topUpId);
    assertThat(ids(page(alice, aliceWallet, "?type=TRANSFER_OUT").get("items")))
        .containsExactly(outId);
    assertThat(ids(page(alice, aliceWallet, "?type=TRANSFER_IN").get("items")))
        .containsExactly(inId);
  }

  @Test
  void typeFilterAppliesAcrossPages() {
    for (int i = 0; i < 6; i++) {
      topUp(aliceWallet, alice, 10_000);
      transfer(alice, aliceWallet, bobNumber, 100, null);
    }
    List<JsonNode> pages = walk(alice, aliceWallet, "type=TRANSFER_OUT&limit=4", null);
    List<String> walked = concatIds(pages);
    assertThat(walked).hasSize(6);
    for (JsonNode p : pages) {
      p.get("items").forEach(i -> assertThat(i.get("type").asString()).isEqualTo("TRANSFER_OUT"));
    }
  }

  @Test
  void dateRangeIsFromInclusiveToExclusive() {
    for (int i = 1; i <= 5; i++) {
      topUp(aliceWallet, alice, i);
    }
    JsonNode items = page(alice, aliceWallet, "").get("items"); // newest first: 5,4,3,2,1
    String t3 = items.get(2).get("createdAt").asString(); // the top-up of 3

    var fromT3 = page(alice, aliceWallet, "?from=" + encode(t3)).get("items");
    assertThat(amounts(fromT3)).containsExactly(5L, 4L, 3L);

    var toT3 = page(alice, aliceWallet, "?to=" + encode(t3)).get("items");
    assertThat(amounts(toT3)).containsExactly(2L, 1L);

    String t5 = items.get(0).get("createdAt").asString();
    var between = page(alice, aliceWallet, "?from=" + encode(t3) + "&to=" + encode(t5));
    assertThat(amounts(between.get("items"))).containsExactly(4L, 3L);

    // An offset is accepted too ("+" must be URL-encoded).
    var withOffset = page(alice, aliceWallet, "?from=" + encode(plusSevenHours(t3)));
    assertThat(amounts(withOffset.get("items"))).containsExactly(5L, 4L, 3L);
  }

  // ---- input validation -----------------------------------------------------------------------

  @Test
  void invalidQueryParametersAreRejected() {
    record Case(String query, String code) {}
    for (Case c :
        List.of(
            new Case("?limit=0", "VALIDATION_FAILED"),
            new Case("?limit=101", "VALIDATION_FAILED"),
            new Case("?limit=ten", "MALFORMED_REQUEST"),
            new Case("?type=BOGUS", "MALFORMED_REQUEST"),
            new Case("?from=yesterday", "MALFORMED_REQUEST"),
            new Case("?from=2026-12-02T00:00:00Z&to=2026-12-01T00:00:00Z", "VALIDATION_FAILED"),
            new Case("?cursor=not-a-cursor", "MALFORMED_REQUEST"),
            new Case("?cursor=" + b64("v1:abc:" + UUID.randomUUID()), "MALFORMED_REQUEST"),
            new Case("?cursor=" + b64("v2:1:" + UUID.randomUUID()), "MALFORMED_REQUEST"))) {
      var r = api.get(path(aliceWallet) + c.query(), alice);
      assertThat(r.status()).as(c.query()).isEqualTo(400);
      assertThat(r.json().get("code").asString()).as(c.query()).isEqualTo(c.code());
    }
    var badCursor = api.get(path(aliceWallet) + "?cursor=not-a-cursor", alice);
    assertThat(badCursor.json().get("detail").asString()).isEqualTo("Invalid cursor");
  }

  // ---- ownership ------------------------------------------------------------------------------

  @Test
  void anotherUsersHistoryIsNotFoundExactlyLikeAMissingWallet() {
    topUp(aliceWallet, alice, 1_000);
    for (int i = 0; i < 3; i++) {
      topUp(aliceWallet, alice, 1);
    }
    String aliceCursor = page(alice, aliceWallet, "?limit=2").get("nextCursor").asString();

    var foreign = api.get(path(aliceWallet), bob);
    var foreignWithCursor = api.get(path(aliceWallet) + "?cursor=" + aliceCursor, bob);
    var missing = api.get(path(UUID.randomUUID().toString()), bob);

    for (var r : List.of(foreign, foreignWithCursor)) {
      assertThat(r.status()).isEqualTo(404);
      assertThat(strip(r.json())).isEqualTo(strip(missing.json()));
    }
    // A cursor from Alice's wallet only positions Bob's own history; it can't reach hers.
    JsonNode bobsPage = page(bob, bobWallet, "?cursor=" + aliceCursor);
    assertThat(bobsPage.get("items").isEmpty()).isTrue();
  }

  @Test
  void adminHasNoBypassAndAnonymousIsUnauthorized() {
    topUp(aliceWallet, alice, 1_000);
    assertThat(api.get(path(aliceWallet), api.loginAsAdmin()).status()).isEqualTo(404);
    assertThat(api.get(path(aliceWallet), null).status()).isEqualTo(401);
  }

  @Test
  void aFrozenWalletsHistoryIsStillVisibleToItsOwner() {
    String id = topUp(aliceWallet, alice, 1_000);
    owner.jdbc().update("UPDATE wallets SET status = 'FROZEN' WHERE id = ?::uuid", aliceWallet);
    assertThat(ids(page(alice, aliceWallet, "").get("items"))).containsExactly(id);
  }

  // ---- helpers --------------------------------------------------------------------------------

  private static String path(String walletId) {
    return "/api/v1/wallets/" + walletId + "/transactions";
  }

  private JsonNode page(String token, String walletId, String query) {
    var r = api.get(path(walletId) + query, token);
    assertThat(r.status()).as(r.body()).isEqualTo(200);
    return r.json();
  }

  /** Follows nextCursor to the end; {@code between} runs between page requests. */
  private List<JsonNode> walk(
      String token, String walletId, String query, @Nullable Runnable between) {
    List<JsonNode> pages = new ArrayList<>();
    String cursor = null;
    do {
      String q = "?" + query + (cursor == null ? "" : "&cursor=" + cursor);
      JsonNode p = page(token, walletId, q);
      pages.add(p);
      cursor = p.get("nextCursor").isNull() ? null : p.get("nextCursor").asString();
      if (between != null) {
        between.run();
      }
      assertThat(pages).as("walk terminates").hasSizeLessThan(100);
    } while (cursor != null);
    return pages;
  }

  private int keepTransferring(String token, String from, String toNumber, AtomicBoolean stop) {
    int n = 0;
    while (!stop.get()) {
      if (transferRaw(token, from, toNumber, 1).status() == 201) {
        n++;
      }
    }
    return n;
  }

  private String topUp(String walletId, String token, long amount) {
    var r =
        api.post("/api/v1/wallets/" + walletId + "/top-ups", "{\"amount\":" + amount + "}", token);
    assertThat(r.status()).as(r.body()).isEqualTo(201);
    return r.json().get("id").asString();
  }

  private String transfer(
      String token, String from, String toNumber, long amount, @Nullable String note) {
    var r = transferRaw(token, from, toNumber, amount, note);
    assertThat(r.status()).as(r.body()).isEqualTo(201);
    return r.json().get("id").asString();
  }

  private ApiClient.Response transferRaw(String token, String from, String toNumber, long amount) {
    return transferRaw(token, from, toNumber, amount, null);
  }

  private ApiClient.Response transferRaw(
      String token, String from, String toNumber, long amount, @Nullable String note) {
    String body =
        "{\"fromWalletId\":\"%s\",\"toWalletNumber\":\"%s\",\"amount\":%d%s}"
            .formatted(from, toNumber, amount, note == null ? "" : ",\"note\":\"" + note + "\"");
    return api.post("/api/v1/transfers", body, token);
  }

  private long balance(String walletId, String token) {
    return api.get("/api/v1/wallets/" + walletId, token).json().get("balance").asLong();
  }

  private static void assertItem(
      JsonNode item,
      String type,
      long amount,
      @Nullable String counterparty,
      @Nullable String note) {
    assertThat(item.get("type").asString()).isEqualTo(type);
    assertThat(item.get("amount").asLong()).isEqualTo(amount);
    assertThat(textOrNull(item.get("counterpartyWalletNumber"))).isEqualTo(counterparty);
    assertThat(textOrNull(item.get("note"))).isEqualTo(note);
  }

  private static @Nullable String textOrNull(JsonNode node) {
    return node.isNull() ? null : node.asString();
  }

  private static List<String> ids(JsonNode items) {
    var ids = new ArrayList<String>();
    items.forEach(i -> ids.add(i.get("id").asString()));
    return ids;
  }

  private static List<Long> amounts(JsonNode items) {
    var amounts = new ArrayList<Long>();
    items.forEach(i -> amounts.add(i.get("amount").asLong()));
    return amounts;
  }

  private static List<String> concatIds(List<JsonNode> pages) {
    var all = new ArrayList<String>();
    pages.forEach(p -> all.addAll(ids(p.get("items"))));
    assertThat(new HashSet<>(all)).as("no duplicates").hasSameSizeAs(all);
    return all;
  }

  /** Strictly descending createdAt across the whole walk (ties are broken by entry id). */
  private static void assertNewestFirst(List<JsonNode> pages) {
    Instant previous = Instant.MAX;
    for (JsonNode p : pages) {
      for (JsonNode item : p.get("items")) {
        Instant at = Instant.parse(item.get("createdAt").asString());
        assertThat(at).isBeforeOrEqualTo(previous);
        previous = at;
      }
    }
  }

  private static JsonNode strip(JsonNode problem) {
    var copy = (ObjectNode) problem.deepCopy();
    copy.remove("requestId");
    copy.remove("instance");
    return copy;
  }

  private static String encode(String value) {
    return URLEncoder.encode(value, StandardCharsets.UTF_8);
  }

  private static String b64(String raw) {
    return Base64.getUrlEncoder()
        .withoutPadding()
        .encodeToString(raw.getBytes(StandardCharsets.UTF_8));
  }

  private static String plusSevenHours(String utcInstant) {
    return Instant.parse(utcInstant).atOffset(ZoneOffset.ofHours(7)).toString();
  }

  private static void sleepMillis(long millis) {
    try {
      Thread.sleep(millis);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }
}
