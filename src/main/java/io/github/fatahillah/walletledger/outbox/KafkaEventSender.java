package io.github.fatahillah.walletledger.outbox;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.Producer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.clients.producer.RecordMetadata;
import org.apache.kafka.common.KafkaException;
import org.apache.kafka.common.serialization.StringSerializer;

/**
 * Sends outbox messages with an idempotent producer ({@code acks=all}), key = wallet id, value =
 * the stored JSON, and waits for every acknowledgement.
 *
 * <p>Ordering: the producer is idempotent with at most 5 requests in flight, so records for one
 * partition (one wallet's key always maps to one partition) are written in send order, even when
 * the client retries. If one of them fails, the later ones for that partition fail too.
 *
 * <p>Topic auto-creation: the Kafka producer has no setting for it (only the consumer has {@code
 * allow.auto.create.topics}); the broker's {@code auto.create.topics.enable=false} turns it off.
 * With it off, a missing topic makes {@code send} fail after {@code max.block.ms}.
 */
public final class KafkaEventSender implements EventSender, AutoCloseable {

  private static final Duration CLOSE_TIMEOUT = Duration.ofSeconds(5);

  private final Producer<String, String> producer;
  private final String topic;
  private final Duration ackTimeout;

  KafkaEventSender(Producer<String, String> producer, String topic, Duration sendTimeout) {
    this.producer = producer;
    this.topic = topic;
    // The producer fails each record by delivery.timeout.ms (= sendTimeout); the margin only
    // guards against waiting forever.
    this.ackTimeout = sendTimeout.plusSeconds(5);
  }

  /** A sender with a new producer built from {@code properties}. */
  public static KafkaEventSender create(OutboxPublisherProperties properties) {
    return new KafkaEventSender(
        new KafkaProducer<>(producerConfig(properties)),
        properties.topic(),
        properties.sendTimeout());
  }

  static Map<String, Object> producerConfig(OutboxPublisherProperties properties) {
    long timeoutMs = properties.sendTimeout().toMillis();
    long lingerMs = Math.min(5, timeoutMs / 2);
    return Map.ofEntries(
        Map.entry(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, properties.requireBootstrapServers()),
        Map.entry(ProducerConfig.CLIENT_ID_CONFIG, "wallet-ledger-api-outbox"),
        Map.entry(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class),
        Map.entry(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer.class),
        Map.entry(ProducerConfig.ENABLE_IDEMPOTENCE_CONFIG, true),
        Map.entry(ProducerConfig.ACKS_CONFIG, "all"),
        Map.entry(ProducerConfig.MAX_IN_FLIGHT_REQUESTS_PER_CONNECTION, 5),
        Map.entry(ProducerConfig.LINGER_MS_CONFIG, lingerMs),
        // Kafka requires delivery.timeout.ms >= linger.ms + request.timeout.ms.
        Map.entry(ProducerConfig.DELIVERY_TIMEOUT_MS_CONFIG, (int) timeoutMs),
        Map.entry(ProducerConfig.REQUEST_TIMEOUT_MS_CONFIG, (int) (timeoutMs - lingerMs)),
        // How long send() may block waiting for metadata (an unreachable broker, a missing topic).
        Map.entry(ProducerConfig.MAX_BLOCK_MS_CONFIG, timeoutMs));
  }

  @Override
  public void sendAll(List<OutboxMessage> messages) {
    List<Future<RecordMetadata>> acks = new ArrayList<>(messages.size());
    try {
      for (OutboxMessage message : messages) {
        acks.add(producer.send(new ProducerRecord<>(topic, message.key(), message.value())));
      }
    } catch (KafkaException e) {
      throw new OutboxSendException("Could not send an outbox event to Kafka", e);
    }

    long deadline = System.nanoTime() + ackTimeout.toNanos();
    for (Future<RecordMetadata> ack : acks) {
      try {
        ack.get(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
      } catch (ExecutionException e) {
        throw new OutboxSendException("Kafka did not acknowledge an outbox event", e.getCause());
      } catch (TimeoutException e) {
        throw new OutboxSendException("Timed out waiting for Kafka to acknowledge", e);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new OutboxSendException("Interrupted waiting for Kafka", e);
      }
    }
  }

  @Override
  public void close() {
    producer.close(CLOSE_TIMEOUT); // the no-argument close() can wait forever for a lost broker
  }

  /** A batch was not fully acknowledged; the caller rolls back and retries later. */
  static final class OutboxSendException extends RuntimeException {
    OutboxSendException(String message, Throwable cause) {
      super(message, cause);
    }
  }
}
