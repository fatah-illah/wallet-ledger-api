package io.github.fatahillah.walletledger.outbox;

import java.time.Duration;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * {@code app.outbox.publisher.*}. The publisher is off unless {@code enabled} is true; then {@code
 * bootstrapServers} is required.
 *
 * @param topic the Kafka topic (the contract's {@code wallet.transfers})
 * @param batchSize the most rows sent in one transaction
 * @param pollInterval the pause between polls
 * @param sendTimeout how long a batch may wait for the broker before it counts as failed
 * @param backoffInitial the wait after the first failed batch; doubled per failure up to {@code
 *     backoffMax}
 * @param backlogLogInterval how often the unpublished backlog is logged
 */
@ConfigurationProperties("app.outbox.publisher")
public record OutboxPublisherProperties(
    boolean enabled,
    @Nullable String bootstrapServers,
    String topic,
    int batchSize,
    Duration pollInterval,
    Duration sendTimeout,
    Duration backoffInitial,
    Duration backoffMax,
    Duration backlogLogInterval) {

  public OutboxPublisherProperties {
    if (topic.isBlank()) {
      throw new IllegalArgumentException("app.outbox.publisher.topic must not be blank");
    }
    if (batchSize < 1 || batchSize > 1_000) {
      throw new IllegalArgumentException("app.outbox.publisher.batch-size must be 1..1000");
    }
    requirePositive(pollInterval, "poll-interval");
    requirePositive(sendTimeout, "send-timeout");
    requirePositive(backoffInitial, "backoff-initial");
    requirePositive(backlogLogInterval, "backlog-log-interval");
    if (backoffMax.compareTo(backoffInitial) < 0) {
      throw new IllegalArgumentException(
          "app.outbox.publisher.backoff-max must not be shorter than backoff-initial");
    }
    if (sendTimeout.toMillis() < 2) {
      throw new IllegalArgumentException("app.outbox.publisher.send-timeout must be at least 2ms");
    }
  }

  /** The bootstrap servers; fails when the publisher is enabled without them. */
  String requireBootstrapServers() {
    if (bootstrapServers == null || bootstrapServers.isBlank()) {
      throw new IllegalStateException(
          "app.outbox.publisher.bootstrap-servers (KAFKA_BOOTSTRAP_SERVERS) is required when the"
              + " outbox publisher is enabled");
    }
    return bootstrapServers;
  }

  private static void requirePositive(Duration value, String name) {
    if (value.isNegative() || value.isZero()) {
      throw new IllegalArgumentException("app.outbox.publisher." + name + " must be positive");
    }
  }
}
