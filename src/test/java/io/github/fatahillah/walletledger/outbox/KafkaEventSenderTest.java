package io.github.fatahillah.walletledger.outbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import org.apache.kafka.clients.producer.MockProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.common.KafkaException;
import org.apache.kafka.common.errors.TimeoutException;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.Test;

class KafkaEventSenderTest {

  private static final OutboxMessage FIRST =
      new OutboxMessage(UUID.randomUUID(), "w-1", "{\"a\":1}");
  private static final OutboxMessage SECOND =
      new OutboxMessage(UUID.randomUUID(), "w-1", "{\"a\":2}");

  @Test
  void theProducerIsIdempotentWithAcksAll() {
    Map<String, Object> config =
        KafkaEventSender.producerConfig(properties(Duration.ofSeconds(10)));

    assertThat(config)
        .containsEntry(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, "kafka:9092")
        .containsEntry(ProducerConfig.ENABLE_IDEMPOTENCE_CONFIG, true)
        .containsEntry(ProducerConfig.ACKS_CONFIG, "all")
        .containsEntry(ProducerConfig.MAX_IN_FLIGHT_REQUESTS_PER_CONNECTION, 5)
        .containsEntry(ProducerConfig.DELIVERY_TIMEOUT_MS_CONFIG, 10_000)
        .containsEntry(ProducerConfig.MAX_BLOCK_MS_CONFIG, 10_000L);
    // Kafka rejects a config where delivery.timeout.ms < linger.ms + request.timeout.ms.
    long linger = (long) config.get(ProducerConfig.LINGER_MS_CONFIG);
    int request = (int) config.get(ProducerConfig.REQUEST_TIMEOUT_MS_CONFIG);
    assertThat(linger + request).isLessThanOrEqualTo(10_000);
  }

  @Test
  void bootstrapServersAreRequired() {
    var noServers =
        new OutboxPublisherProperties(
            true,
            " ",
            "wallet.transfers",
            100,
            Duration.ofMillis(500),
            Duration.ofSeconds(10),
            Duration.ofSeconds(1),
            Duration.ofSeconds(30),
            Duration.ofMinutes(1));
    assertThatThrownBy(() -> KafkaEventSender.producerConfig(noServers))
        .hasMessageContaining("KAFKA_BOOTSTRAP_SERVERS");
  }

  @Test
  void sendsInOrderToTheTopicWithTheWalletAsKey() {
    var producer = new MockProducer<>(true, null, new StringSerializer(), new StringSerializer());
    var sender = new KafkaEventSender(producer, "wallet.transfers", Duration.ofSeconds(1));

    sender.sendAll(List.of(FIRST, SECOND));

    assertThat(producer.history())
        .extracting(r -> r.topic() + " " + r.key() + " " + r.value())
        .containsExactly("wallet.transfers w-1 {\"a\":1}", "wallet.transfers w-1 {\"a\":2}");
  }

  @Test
  void anUnacknowledgedMessageFailsTheWholeBatch() throws Exception {
    var producer = new MockProducer<>(false, null, new StringSerializer(), new StringSerializer());
    var sender = new KafkaEventSender(producer, "wallet.transfers", Duration.ofSeconds(5));

    CompletableFuture<Void> sending =
        CompletableFuture.runAsync(() -> sender.sendAll(List.of(FIRST, SECOND)));
    while (producer.history().size() < 2) {
      Thread.onSpinWait();
    }
    producer.completeNext();
    producer.errorNext(new TimeoutException("broker gone"));

    assertThatThrownBy(sending::get)
        .isInstanceOf(ExecutionException.class)
        .cause()
        .isInstanceOf(KafkaEventSender.OutboxSendException.class)
        .hasRootCauseMessage("broker gone");
  }

  @Test
  void aSendThatCannotStartFailsTheBatch() {
    var producer = new MockProducer<>(true, null, new StringSerializer(), new StringSerializer());
    producer.sendException = new KafkaException("no metadata");
    var sender = new KafkaEventSender(producer, "wallet.transfers", Duration.ofSeconds(1));

    assertThatThrownBy(() -> sender.sendAll(List.of(FIRST)))
        .isInstanceOf(KafkaEventSender.OutboxSendException.class)
        .hasRootCauseMessage("no metadata");
  }

  @Test
  void backoffDoublesUpToTheMaximum() {
    var backoff = new Backoff(Duration.ofSeconds(1), Duration.ofSeconds(30));
    assertThat(backoff.delay(1)).isEqualTo(Duration.ofSeconds(1));
    assertThat(backoff.delay(2)).isEqualTo(Duration.ofSeconds(2));
    assertThat(backoff.delay(5)).isEqualTo(Duration.ofSeconds(16));
    assertThat(backoff.delay(6)).isEqualTo(Duration.ofSeconds(30));
    assertThat(backoff.delay(1_000)).isEqualTo(Duration.ofSeconds(30));
  }

  private static OutboxPublisherProperties properties(Duration sendTimeout) {
    return new OutboxPublisherProperties(
        true,
        "kafka:9092",
        "wallet.transfers",
        100,
        Duration.ofMillis(500),
        sendTimeout,
        Duration.ofSeconds(1),
        Duration.ofSeconds(30),
        Duration.ofMinutes(1));
  }
}
