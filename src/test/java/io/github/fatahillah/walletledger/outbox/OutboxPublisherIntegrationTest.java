package io.github.fatahillah.walletledger.outbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.fatahillah.walletledger.outbox.OutboxPublisher.BatchResult.Outcome;
import io.github.fatahillah.walletledger.support.ApiClient;
import io.github.fatahillah.walletledger.support.IntegrationTest;
import io.github.fatahillah.walletledger.support.KafkaBroker;
import io.github.fatahillah.walletledger.support.OwnerDatabase;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The outbox publisher against a real Kafka broker ({@link KafkaBroker}). The shared test context
 * has the publisher switched off, so each test builds its publishers from the production classes,
 * with its own topic and, where needed, a wrapped {@link EventSender} (a crash, random delays). The
 * scheduled publisher itself is tested in {@link OutboxPublisherSchedulingIntegrationTest}.
 *
 * <p>Each publisher publishes every unpublished row in the database, other tests' rows included;
 * assertions only look at the wallets the test created.
 */
@IntegrationTest
@ExtendWith(OutputCaptureExtension.class)
class OutboxPublisherIntegrationTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  @LocalServerPort int port;
  @Autowired OwnerDatabase owner;
  @Autowired JdbcClient jdbc;
  @Autowired TransactionTemplate transactions;
  @Autowired ApplicationContext context;

  ApiClient api;
  String topic;
  final List<KafkaEventSender> senders = new ArrayList<>();

  @BeforeEach
  void setUp() {
    api = new ApiClient(port);
    topic = "wallet.transfers.test-" + UUID.randomUUID();
    KafkaBroker.createTopic(topic, 6);
  }

  @AfterEach
  void closeSenders() {
    senders.forEach(KafkaEventSender::close);
  }

  @Test
  void offByDefaultSoNoKafkaClientExists() {
    assertThat(context.getBeanNamesForType(OutboxPublisher.class)).isEmpty();
    assertThat(context.getBeanNamesForType(EventSender.class)).isEmpty();
    assertThat(context.getBeanNamesForType(OutboxPublisherProperties.class)).isEmpty();
  }

  @Test
  void eventsArriveKeyedByWalletWithTheStoredValueAndAreMarkedPublished() {
    Party a = party(100_000);
    Party b = party(0);
    assertThat(transfer(a, b, 25_000).status()).isEqualTo(201);

    drain(publisher(kafkaSender(topic), 100));

    List<Row> rows = rows(a.walletId());
    assertThat(rows)
        .extracting(Row::eventType)
        .containsExactly("TopUpCompleted", "TransferCompleted");
    assertThat(rows(b.walletId())).isEmpty();
    List<ConsumerRecord<String, String>> records = KafkaBroker.readAll(topic);

    for (Row row : rows) {
      List<ConsumerRecord<String, String>> mine =
          records.stream().filter(r -> eventId(r).equals(row.eventId())).toList();
      assertThat(mine).as("published exactly once").hasSize(1);
      ConsumerRecord<String, String> record = mine.getFirst();

      assertThat(record.key()).as("key = wallet id").isEqualTo(row.walletId());
      assertThat(record.value()).as("value = stored JSON").isEqualTo(row.value());
      JsonNode value = JSON.readTree(record.value());
      assertThat(value.propertyNames())
          .containsExactlyInAnyOrder(
              "eventId", "eventType", "schemaVersion", "occurredAt", "walletId", "payload");
      assertThat(value.get("walletId").asString()).isEqualTo(record.key());
      assertThat(value.get("eventType").asString()).isEqualTo(row.eventType());
      assertThat(value.get("schemaVersion").isInt()).isTrue();
      assertThat(value.get("occurredAt").asString())
          .matches("\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}\\.\\d{3}Z");
      assertThat(value.get("payload").get("amount").isIntegralNumber()).isTrue();

      assertThat(row.publishedAt()).as("published_at set").isNotNull();
      assertThat(row.publishedAt()).isAfterOrEqualTo(row.createdAt());
    }
  }

  @Test
  void perWalletOrderHoldsAcrossManyConcurrentTransfers() throws Exception {
    Party a = party(20_000);
    Party b = party(20_000);
    Party c = party(20_000);
    Party[] ring = {a, b, c};
    OutboxPublisher publisher = publisher(kafkaSender(topic), 7);

    // Publish continuously while the transfers run, so batches cut through the stream.
    AtomicBoolean stop = new AtomicBoolean();
    ExecutorService background = Executors.newSingleThreadExecutor();
    Future<?> publishing =
        background.submit(() -> {
          while (!stop.get()) {
            publisher.publishBatch();
          }
          return null;
        });

    List<Callable<ApiClient.Response>> calls = new ArrayList<>();
    for (int i = 0; i < 60; i++) {
      Party from = ring[i % 3];
      Party to = ring[(i + 1) % 3];
      long amount = 300 + (i % 4) * 100L;
      calls.add(() -> transfer(from, to, amount));
    }
    for (int i = 0; i < 9; i++) {
      Party target = ring[i % 3];
      calls.add(() -> topUp(target, 200));
    }
    List<ApiClient.Response> responses = runAtOnce(calls);
    assertThat(responses).allSatisfy(r -> assertThat(r.status()).isIn(201, 422));

    stop.set(true);
    publishing.get();
    background.shutdown();
    drain(publisher);

    List<ConsumerRecord<String, String>> records = KafkaBroker.readAll(topic);
    for (Party p : ring) {
      List<String> stored = eventIdsInOrder(p.walletId());
      assertThat(stored).hasSizeGreaterThan(10);
      assertThat(firstSeenOrder(records, p.walletId()))
          .as("wallet %s: events in the order they committed", p.walletId())
          .containsExactlyElementsOf(stored);
      assertThat(rows(p.walletId())).allSatisfy(r -> assertThat(r.publishedAt()).isNotNull());
    }
  }

  /**
   * Two publishers (two app instances) work at the same time with small batches, and older batches
   * are delayed more than newer ones. Only one may have a batch in flight, so one wallet's events
   * still arrive in order. With FOR UPDATE SKIP LOCKED instead of the advisory lock, the publishers
   * take different batches at once and this test fails.
   */
  @Test
  void twoPublishersNeverPublishOneWalletsEventsOutOfOrder() throws Exception {
    Party a = party(50_000);
    Party b = party(50_000);
    for (int i = 0; i < 30; i++) {
      assertThat(transfer(i % 2 == 0 ? a : b, i % 2 == 0 ? b : a, 100 + i).status()).isEqualTo(201);
    }

    List<String> order =
        owner
            .jdbc()
            .queryForList(
                "SELECT event_id::text FROM outbox_events"
                    + " WHERE wallet_id IN (?::uuid, ?::uuid) ORDER BY event_id",
                String.class,
                a.walletId(),
                b.walletId());
    OutboxPublisher first = publisher(olderEventsSentMoreSlowly(kafkaSender(topic), order), 3);
    OutboxPublisher second = publisher(olderEventsSentMoreSlowly(kafkaSender(topic), order), 3);
    var outcomes = new ConcurrentLinkedQueue<Outcome>();

    var start = new CountDownLatch(1);
    try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
      List<Future<?>> runs = new ArrayList<>();
      for (OutboxPublisher publisher : List.of(first, second)) {
        runs.add(
            pool.submit(() -> {
              start.await();
              long deadline = System.nanoTime() + Duration.ofSeconds(60).toNanos();
              while (unpublished(a, b) > 0 && System.nanoTime() < deadline) {
                outcomes.add(publisher.publishBatch().outcome());
              }
              return null;
            }));
      }
      start.countDown();
      for (Future<?> run : runs) {
        run.get();
      }
    }

    assertThat(unpublished(a, b)).isZero();
    List<ConsumerRecord<String, String>> records = KafkaBroker.readAll(topic);
    for (Party p : List.of(a, b)) {
      assertThat(firstSeenOrder(records, p.walletId()))
          .as("wallet %s: events in the order they committed", p.walletId())
          .containsExactlyElementsOf(eventIdsInOrder(p.walletId()));
    }
    assertThat(outcomes)
        .as("both publishers ran at once and one found the lock taken")
        .contains(Outcome.PUBLISHED, Outcome.LOCK_HELD_ELSEWHERE);
  }

  @Test
  void aCrashAfterTheSendButBeforeTheCommitRepublishesTheRow() {
    OutboxPublisher normal = publisher(kafkaSender(topic), 100);
    drain(normal); // start with an empty backlog: the next batch is exactly this test's row
    Party a = party(5_000);
    String eventId = rows(a.walletId()).getFirst().eventId();

    KafkaEventSender real = kafkaSender(topic);
    AtomicInteger calls = new AtomicInteger();
    EventSender crashesOnce =
        messages -> {
          real.sendAll(messages); // acknowledged by the broker...
          if (calls.incrementAndGet() == 1) {
            throw new IllegalStateException("simulated crash before commit"); // ...never marked
          }
        };
    OutboxPublisher publisher = publisher(crashesOnce, 100);

    assertThatThrownBy(publisher::publishBatch).hasMessageContaining("simulated crash");
    assertThat(rows(a.walletId()).getFirst().publishedAt()).as("rolled back").isNull();
    assertThat(recordsFor(eventId)).hasSize(1);

    assertThat(publisher.publishBatch())
        .isEqualTo(new OutboxPublisher.BatchResult(Outcome.PUBLISHED, 1));
    assertThat(rows(a.walletId()).getFirst().publishedAt()).isNotNull();
    List<ConsumerRecord<String, String>> both = recordsFor(eventId);
    assertThat(both).as("sent again: at least once").hasSize(2);
    assertThat(both.get(1).value()).isEqualTo(both.get(0).value());
    assertThat(both.get(1).key()).isEqualTo(both.get(0).key());
  }

  @Test
  void aMissingTopicFailsTheBatchAndIsNotCreated() {
    drain(publisher(kafkaSender(topic), 100));
    Party a = party(1_000);
    String missing = "wallet.transfers.missing-" + UUID.randomUUID();

    OutboxPublisher toMissing = publisher(kafkaSender(missing), 100);
    assertThatThrownBy(toMissing::publishBatch)
        .isInstanceOf(KafkaEventSender.OutboxSendException.class);

    assertThat(rows(a.walletId())).allSatisfy(r -> assertThat(r.publishedAt()).isNull());
    assertThat(KafkaBroker.topics()).doesNotContain(missing);

    drain(publisher(kafkaSender(topic), 100)); // nothing was skipped or lost
    assertThat(rows(a.walletId())).allSatisfy(r -> assertThat(r.publishedAt()).isNotNull());
  }

  @Test
  void theBacklogIsLoggedAndReadinessIgnoresIt(CapturedOutput output) {
    OutboxPublisher publisher = publisher(kafkaSender(topic), 100);
    drain(publisher);
    party(1_000);
    party(1_000);

    publisher.logBacklog();

    assertThat(output.getOut()).contains("Outbox backlog: 2 unpublished, oldest ");
    assertThat(output.getOut()).contains("\"outboxBacklog\":2");
    assertThat(api.get("/actuator/health/readiness", null).status()).isEqualTo(200);
    drain(publisher);
  }

  // ---- helpers --------------------------------------------------------------------------------

  private record Party(String token, String walletId, String walletNumber) {}

  private record Row(
      String eventId,
      String eventType,
      String walletId,
      String value,
      OffsetDateTime createdAt,
      OffsetDateTime publishedAt) {}

  private OutboxPublisherProperties properties(String topicName, int batchSize) {
    return new OutboxPublisherProperties(
        true,
        KafkaBroker.bootstrapServers(),
        topicName,
        batchSize,
        Duration.ofMillis(100),
        Duration.ofSeconds(3),
        Duration.ofMillis(100),
        Duration.ofSeconds(1),
        Duration.ofMinutes(1));
  }

  private KafkaEventSender kafkaSender(String topicName) {
    KafkaEventSender sender = KafkaEventSender.create(properties(topicName, 100));
    senders.add(sender);
    return sender;
  }

  private OutboxPublisher publisher(EventSender sender, int batchSize) {
    return new OutboxPublisher(
        new OutboxStore(jdbc), sender, transactions, properties(topic, batchSize));
  }

  /**
   * An adversarial network: a batch waits 5 ms for every newer event in {@code order} before it is
   * sent, so a newer batch sent by another publisher at the same time overtakes an older one. With
   * only one batch in flight at a time (the advisory lock), the waits can't change the order.
   */
  private static EventSender olderEventsSentMoreSlowly(EventSender sender, List<String> order) {
    return messages -> {
      int rank =
          messages.stream()
              .mapToInt(m -> order.indexOf(m.eventId().toString()))
              .filter(i -> i >= 0)
              .min()
              .orElse(order.size());
      try {
        Thread.sleep(5L * (order.size() - rank));
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new IllegalStateException(e);
      }
      sender.sendAll(messages);
    };
  }

  /** Publishes until nothing is left (fails the test if a batch fails). */
  private static void drain(OutboxPublisher publisher) {
    for (int i = 0; i < 10_000; i++) {
      if (publisher.publishBatch().outcome() == Outcome.NOTHING_TO_PUBLISH) {
        return;
      }
    }
    throw new IllegalStateException("outbox did not drain");
  }

  private Party party(long initialBalance) {
    String token = api.registerNewUser("publisher-pw-1").get("accessToken").asString();
    JsonNode wallet = api.post("/api/v1/wallets", "", token).json();
    var party =
        new Party(token, wallet.get("id").asString(), wallet.get("walletNumber").asString());
    if (initialBalance > 0) {
      assertThat(topUp(party, initialBalance).status()).isEqualTo(201);
    }
    return party;
  }

  private ApiClient.Response topUp(Party p, long amount) {
    return api.post(
        "/api/v1/wallets/" + p.walletId() + "/top-ups", "{\"amount\":" + amount + "}", p.token());
  }

  private ApiClient.Response transfer(Party from, Party to, long amount) {
    return api.post(
        "/api/v1/transfers",
        "{\"fromWalletId\":\"%s\",\"toWalletNumber\":\"%s\",\"amount\":%d}"
            .formatted(from.walletId(), to.walletNumber(), amount),
        from.token());
  }

  private List<Row> rows(String walletId) {
    return owner
        .jdbc()
        .query(
            """
            SELECT event_id::text, event_type, wallet_id::text, value::text, created_at,
                   published_at
            FROM outbox_events WHERE wallet_id = ?::uuid ORDER BY event_id\
            """,
            (rs, i) ->
                new Row(
                    rs.getString(1),
                    rs.getString(2),
                    rs.getString(3),
                    rs.getString(4),
                    rs.getObject(5, OffsetDateTime.class),
                    rs.getObject(6, OffsetDateTime.class)),
            walletId);
  }

  private List<String> eventIdsInOrder(String walletId) {
    return rows(walletId).stream().map(Row::eventId).toList();
  }

  private long unpublished(Party a, Party b) {
    Long n =
        owner
            .jdbc()
            .queryForObject(
                "SELECT count(*) FROM outbox_events"
                    + " WHERE published_at IS NULL AND wallet_id IN (?::uuid, ?::uuid)",
                Long.class,
                a.walletId(),
                b.walletId());
    return n == null ? 0 : n;
  }

  private List<ConsumerRecord<String, String>> recordsFor(String eventId) {
    return KafkaBroker.readAll(topic).stream().filter(r -> eventId(r).equals(eventId)).toList();
  }

  /** The wallet's event ids in the order they first appear on its partition (dedup by eventId). */
  private static List<String> firstSeenOrder(
      List<ConsumerRecord<String, String>> records, String walletId) {
    var seen = new LinkedHashSet<String>();
    records.stream().filter(r -> walletId.equals(r.key())).forEach(r -> seen.add(eventId(r)));
    return List.copyOf(seen);
  }

  private static String eventId(ConsumerRecord<String, String> record) {
    return JSON.readTree(record.value()).get("eventId").asString();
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
