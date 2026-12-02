package io.github.fatahillah.walletledger.outbox;

import java.time.Duration;
import java.util.List;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Publishes outbox rows to Kafka, oldest first, at least once.
 *
 * <p>One transaction per batch: take the publisher's advisory lock (skip the batch if another
 * publisher holds it), read up to {@code batchSize} unpublished rows in event_id order, send them
 * and wait for every acknowledgement, mark them published, commit. A failure anywhere rolls the
 * batch back, so its rows stay unpublished and are sent again later; a row is never skipped. A
 * crash between the acknowledgement and the commit sends the row again (consumers dedupe by
 * eventId).
 *
 * <p>Why a lock and not {@code FOR UPDATE SKIP LOCKED}: with SKIP LOCKED, two publishers would take
 * different batches at the same time, and a later batch could reach Kafka first, putting one
 * wallet's events out of order. With the lock, only one batch is in flight at a time.
 *
 * <p>Runs on the scheduler thread, never on a request thread: a slow or unreachable Kafka delays
 * publishing but not the API.
 */
public class OutboxPublisher {

  private static final Logger log = LoggerFactory.getLogger(OutboxPublisher.class);

  private final OutboxStore store;
  private final EventSender sender;
  private final TransactionTemplate transactions;
  private final int batchSize;
  private final Backoff backoff;

  private int failures;
  private long retryAtNanos;

  OutboxPublisher(
      OutboxStore store,
      EventSender sender,
      TransactionTemplate transactions,
      OutboxPublisherProperties properties) {
    this.store = store;
    this.sender = sender;
    this.transactions = transactions;
    this.batchSize = properties.batchSize();
    this.backoff = new Backoff(properties.backoffInitial(), properties.backoffMax());
  }

  /** The outcome of one batch. */
  record BatchResult(Outcome outcome, int published) {
    enum Outcome {
      PUBLISHED,
      NOTHING_TO_PUBLISH,
      LOCK_HELD_ELSEWHERE
    }
  }

  /**
   * Publishes one batch in one transaction.
   *
   * @throws RuntimeException if the batch could not be published; it has been rolled back
   */
  BatchResult publishBatch() {
    return Objects.requireNonNull(
        transactions.execute(status -> {
          if (!store.tryLock()) {
            return new BatchResult(BatchResult.Outcome.LOCK_HELD_ELSEWHERE, 0);
          }
          List<OutboxMessage> batch = store.findUnpublished(batchSize);
          if (batch.isEmpty()) {
            return new BatchResult(BatchResult.Outcome.NOTHING_TO_PUBLISH, 0);
          }
          sender.sendAll(batch);
          store.markPublished(batch.stream().map(OutboxMessage::eventId).toList());
          return new BatchResult(BatchResult.Outcome.PUBLISHED, batch.size());
        }));
  }

  /**
   * One poll: publishes batches until the backlog is drained, the lock is busy or a batch fails.
   * After a failure, polls are skipped until the backoff has passed.
   */
  @Scheduled(
      initialDelayString = "${app.outbox.publisher.poll-interval}",
      fixedDelayString = "${app.outbox.publisher.poll-interval}")
  synchronized void poll() {
    if (failures > 0 && System.nanoTime() - retryAtNanos < 0) {
      return;
    }
    try {
      BatchResult result;
      do {
        result = publishBatch();
      } while (result.outcome() == BatchResult.Outcome.PUBLISHED
          && result.published() == batchSize);
      if (failures > 0) {
        log.info("Outbox publishing resumed after {} failed attempts", failures);
        failures = 0;
      }
    } catch (RuntimeException e) {
      failures++;
      Duration delay = backoff.delay(failures);
      retryAtNanos = System.nanoTime() + delay.toNanos();
      // The batch was rolled back: its rows are still unpublished and will be sent again.
      // Only the error is logged, never an event value.
      log.warn(
          "Outbox publish failed (attempt {}), rows stay unpublished; retrying in {} ms: {}",
          failures,
          delay.toMillis(),
          describe(e));
    }
  }

  /** Logs the unpublished backlog. Informational only: it never affects readiness. */
  @Scheduled(
      initialDelayString = "${app.outbox.publisher.backlog-log-interval}",
      fixedDelayString = "${app.outbox.publisher.backlog-log-interval}")
  void logBacklog() {
    OutboxStore.Backlog backlog = store.backlog();
    log.atInfo()
        .addKeyValue("outboxBacklog", backlog.count())
        .addKeyValue("outboxOldestAgeSeconds", backlog.oldestAge().toSeconds())
        .log(
            "Outbox backlog: {} unpublished, oldest {} s",
            backlog.count(),
            backlog.oldestAge().toSeconds());
  }

  private static String describe(Throwable e) {
    var text = new StringBuilder(e.toString());
    for (Throwable cause = e.getCause(); cause != null; cause = cause.getCause()) {
      text.append(" <- ").append(cause);
    }
    return text.toString();
  }
}
