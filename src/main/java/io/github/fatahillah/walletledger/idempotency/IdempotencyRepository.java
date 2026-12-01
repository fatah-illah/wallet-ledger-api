package io.github.fatahillah.walletledger.idempotency;

import java.time.Duration;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class IdempotencyRepository {

  record Stored(String requestHash, int responseStatus, String responseBody) {}

  private final JdbcClient jdbc;

  IdempotencyRepository(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  /**
   * Transaction-scoped advisory lock for one (user, key): true if acquired, false at once if
   * another transaction holds it (that request is still running). Released at commit or rollback.
   */
  boolean tryLock(long lockKey) {
    return jdbc.sql("SELECT pg_try_advisory_xact_lock(:key)")
        .param("key", lockKey)
        .query(Boolean.class)
        .single();
  }

  /** The stored, unexpired result for this key, if any. */
  Optional<Stored> find(UUID userId, String key) {
    return jdbc.sql(
            """
            SELECT request_hash, response_status, response_body FROM idempotency_keys
            WHERE user_id = :userId AND idempotency_key = :key AND expires_at > now()\
            """)
        .param("userId", userId)
        .param("key", key)
        .query((rs, i) ->
            new Stored(
                rs.getString("request_hash"),
                rs.getInt("response_status"),
                rs.getString("response_body")))
        .optional();
  }

  /** Removes this key's row if it has expired, so the key can be used again. */
  void deleteIfExpired(UUID userId, String key) {
    jdbc.sql(
            """
            DELETE FROM idempotency_keys
            WHERE user_id = :userId AND idempotency_key = :key AND expires_at <= now()\
            """)
        .param("userId", userId)
        .param("key", key)
        .update();
  }

  void insert(
      UUID userId,
      String key,
      String requestHash,
      int responseStatus,
      String responseBody,
      Duration ttl) {
    jdbc.sql(
            """
            INSERT INTO idempotency_keys
              (user_id, idempotency_key, request_hash, response_status, response_body, expires_at)
            VALUES
              (:userId, :key, :hash, :status, :body, now() + :ttlSeconds * interval '1 second')\
            """)
        .param("userId", userId)
        .param("key", key)
        .param("hash", requestHash)
        .param("status", responseStatus)
        .param("body", responseBody)
        .param("ttlSeconds", ttl.toSeconds())
        .update();
  }

  int deleteExpired() {
    return jdbc.sql("DELETE FROM idempotency_keys WHERE expires_at <= now()").update();
  }
}
