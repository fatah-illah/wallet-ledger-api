package io.github.fatahillah.walletledger.outbox;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;

/** The publisher's SQL. Every method runs in the caller's transaction (the publisher's batch). */
class OutboxStore {

  /**
   * The publisher's advisory lock, in PostgreSQL's two-key space ("outb", 1), which never overlaps
   * the one-key (bigint) locks the idempotency keys use.
   */
  static final int LOCK_CLASS = 0x6F757462; // "outb"

  static final int LOCK_OBJECT = 1;

  private final JdbcClient jdbc;

  OutboxStore(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  /**
   * Takes the publisher lock for the rest of the transaction, without waiting. False if another
   * publisher (in this or another app instance) holds it.
   */
  boolean tryLock() {
    return Boolean.TRUE.equals(
        jdbc.sql("SELECT pg_try_advisory_xact_lock(:class, :object)")
            .param("class", LOCK_CLASS)
            .param("object", LOCK_OBJECT)
            .query(Boolean.class)
            .single());
  }

  /** The oldest unpublished rows, in event_id order (per wallet, the order they committed). */
  List<OutboxMessage> findUnpublished(int limit) {
    return jdbc.sql(
            """
            SELECT event_id, wallet_id::text AS key, value::text AS value
            FROM outbox_events
            WHERE published_at IS NULL
            ORDER BY event_id
            LIMIT :limit\
            """)
        .param("limit", limit)
        .query((rs, i) ->
            new OutboxMessage(
                rs.getObject("event_id", UUID.class), rs.getString("key"), rs.getString("value")))
        .list();
  }

  /** Marks the rows published (the time the broker acknowledged them). */
  void markPublished(List<UUID> eventIds) {
    int updated =
        jdbc.sql(
                """
                UPDATE outbox_events SET published_at = clock_timestamp()
                WHERE event_id IN (:ids) AND published_at IS NULL\
                """)
            .param("ids", eventIds)
            .update();
    if (updated != eventIds.size()) {
      // Only possible if something else published them; roll back rather than guess.
      throw new IllegalStateException(
          "Expected to mark " + eventIds.size() + " outbox rows published, marked " + updated);
    }
  }

  /** Unpublished rows and the age of the oldest (zero when there are none). */
  Backlog backlog() {
    return jdbc.sql(
            """
            SELECT count(*) AS n,
                   coalesce(extract(epoch FROM clock_timestamp() - min(created_at)), 0) AS age
            FROM outbox_events WHERE published_at IS NULL\
            """)
        .query((rs, i) ->
            new Backlog(rs.getLong("n"), Duration.ofMillis(Math.round(rs.getDouble("age") * 1000))))
        .single();
  }

  record Backlog(long count, Duration oldestAge) {}
}
