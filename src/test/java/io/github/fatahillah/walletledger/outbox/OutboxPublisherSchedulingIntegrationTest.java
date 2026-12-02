package io.github.fatahillah.walletledger.outbox;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.fatahillah.walletledger.support.ApiClient;
import io.github.fatahillah.walletledger.support.IntegrationTest;
import io.github.fatahillah.walletledger.support.KafkaBroker;
import io.github.fatahillah.walletledger.support.OwnerDatabase;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The app with OUTBOX_PUBLISHER_ENABLED: the scheduled publisher publishes on its own, keeps the
 * API working through a Kafka outage, and publishes everything once Kafka is back.
 *
 * <p>Own Spring context (and so its own PostgreSQL), closed after the class so its poller never
 * runs during other tests.
 */
@IntegrationTest
@TestPropertySource(
    properties = {
      "app.outbox.publisher.enabled=true",
      "app.outbox.publisher.poll-interval=100ms",
      "app.outbox.publisher.send-timeout=2s",
      "app.outbox.publisher.backoff-initial=200ms",
      "app.outbox.publisher.backoff-max=1s",
      "app.outbox.publisher.batch-size=10",
      "app.outbox.publisher.backlog-log-interval=500ms"
    })
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@ExtendWith(OutputCaptureExtension.class)
class OutboxPublisherSchedulingIntegrationTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String TOPIC = "wallet.transfers.scheduled-" + UUID.randomUUID();

  @DynamicPropertySource
  static void kafka(DynamicPropertyRegistry registry) {
    KafkaBroker.createTopic(TOPIC, 6);
    registry.add("app.outbox.publisher.bootstrap-servers", KafkaBroker::bootstrapServers);
    registry.add("app.outbox.publisher.topic", () -> TOPIC);
  }

  @LocalServerPort int port;
  @Autowired OwnerDatabase owner;

  ApiClient api;

  @BeforeEach
  void setUp() {
    api = new ApiClient(port);
  }

  @Test
  void theScheduledPublisherSendsNewEvents() {
    String[] party = party(7_000);
    String walletId = party[1];

    waitUntil(Duration.ofSeconds(30), () -> unpublished(walletId) == 0 && count(walletId) == 1);

    List<ConsumerRecord<String, String>> mine =
        KafkaBroker.readAll(TOPIC).stream().filter(r -> walletId.equals(r.key())).toList();
    assertThat(mine).hasSize(1);
    assertThat(JSON.readTree(mine.getFirst().value()).get("eventType").asString())
        .isEqualTo("TopUpCompleted");
  }

  @Test
  void whileKafkaIsDownTheApiWorksAndNothingIsPublishedThenEverythingIsPublished(
      CapturedOutput output) {
    String[] a = party(50_000);
    String[] b = party(0);
    waitUntil(Duration.ofSeconds(30), () -> unpublished(a[1]) == 0);

    int mark = output.getOut().length();
    KafkaBroker.pause();
    try {
      for (int i = 0; i < 5; i++) {
        long started = System.nanoTime();
        assertThat(topUp(a, 1_000).status()).isEqualTo(201);
        assertThat(transfer(a, b, 500).status()).isEqualTo(201);
        assertThat(Duration.ofNanos(System.nanoTime() - started))
            .as("the API does not wait for Kafka")
            .isLessThan(Duration.ofSeconds(2));
      }
      assertThat(api.get("/actuator/health/readiness", null).status())
          .as("a backlog does not fail readiness")
          .isEqualTo(200);

      // The poller has tried, failed and rolled back: nothing from the outage is published.
      waitUntil(
          Duration.ofSeconds(30),
          () -> output.getOut().substring(mark).contains("Outbox publish failed"));
      waitUntil(
          Duration.ofSeconds(10),
          () -> output.getOut().substring(mark).contains("Outbox backlog: "));
      assertThat(unpublished(a[1])).isEqualTo(10);
    } finally {
      KafkaBroker.unpause();
    }

    waitUntil(Duration.ofSeconds(60), () -> unpublished(a[1]) == 0);
    assertThat(output.getOut().substring(mark)).contains("Outbox publishing resumed");

    List<String> stored = eventIdsInOrder(a[1]);
    assertThat(stored).hasSize(11); // the first top-up, 5 top-ups and 5 transfers
    var seen = new LinkedHashSet<String>();
    KafkaBroker.readAll(TOPIC).stream()
        .filter(r -> a[1].equals(r.key()))
        .forEach(r -> seen.add(JSON.readTree(r.value()).get("eventId").asString()));
    assertThat(new ArrayList<>(seen))
        .as("every event arrived, none lost, in order")
        .containsExactlyElementsOf(stored);
  }

  // ---- helpers --------------------------------------------------------------------------------

  /** {token, walletId, walletNumber} */
  private String[] party(long initialBalance) {
    String token = api.registerNewUser("scheduled-pw-1").get("accessToken").asString();
    JsonNode wallet = api.post("/api/v1/wallets", "", token).json();
    String[] party = {token, wallet.get("id").asString(), wallet.get("walletNumber").asString()};
    if (initialBalance > 0) {
      assertThat(topUp(party, initialBalance).status()).isEqualTo(201);
    }
    return party;
  }

  private ApiClient.Response topUp(String[] p, long amount) {
    return api.post("/api/v1/wallets/" + p[1] + "/top-ups", "{\"amount\":" + amount + "}", p[0]);
  }

  private ApiClient.Response transfer(String[] from, String[] to, long amount) {
    return api.post(
        "/api/v1/transfers",
        "{\"fromWalletId\":\"%s\",\"toWalletNumber\":\"%s\",\"amount\":%d}"
            .formatted(from[1], to[2], amount),
        from[0]);
  }

  private long unpublished(String walletId) {
    return count("published_at IS NULL AND wallet_id = ?::uuid", walletId);
  }

  private long count(String walletId) {
    return count("wallet_id = ?::uuid", walletId);
  }

  private long count(String where, String walletId) {
    Long n =
        owner
            .jdbc()
            .queryForObject(
                "SELECT count(*) FROM outbox_events WHERE " + where, Long.class, walletId);
    return n == null ? 0 : n;
  }

  private List<String> eventIdsInOrder(String walletId) {
    return owner
        .jdbc()
        .queryForList(
            "SELECT event_id::text FROM outbox_events WHERE wallet_id = ?::uuid ORDER BY event_id",
            String.class,
            walletId);
  }

  private static void waitUntil(Duration timeout, BooleanSupplier condition) {
    long deadline = System.nanoTime() + timeout.toNanos();
    while (!condition.getAsBoolean()) {
      if (System.nanoTime() > deadline) {
        throw new AssertionError("condition not met within " + timeout);
      }
      try {
        Thread.sleep(100);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new AssertionError(e);
      }
    }
  }
}
