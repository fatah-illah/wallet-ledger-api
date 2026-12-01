package io.github.fatahillah.walletledger.idempotency;

import io.github.fatahillah.walletledger.common.error.ApiException;
import io.github.fatahillah.walletledger.common.error.ErrorCode;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/**
 * Runs a money operation at most once per (user, Idempotency-Key).
 *
 * <p>Everything happens in ONE database transaction, which the operation joins:
 *
 * <ol>
 *   <li>take a transaction-scoped advisory lock for (user, key); if another request holds it, that
 *       request is still running → {@code 409 IDEMPOTENCY_KEY_IN_USE};
 *   <li>look for a stored, unexpired result: same request fingerprint → replay it (no new effects);
 *       different fingerprint → {@code 422 IDEMPOTENCY_KEY_REUSED};
 *   <li>otherwise run the operation and store its result in the same transaction.
 * </ol>
 *
 * The result row and the money movement commit or roll back together. If the operation fails, the
 * transaction rolls back, nothing is stored, and the same key may be retried. The primary key on
 * (user_id, idempotency_key) is the final guard should two requests ever both get past the lock.
 */
@Service
@EnableConfigurationProperties(IdempotencyProperties.class)
public class IdempotencyService {

  private final IdempotencyRepository keys;
  private final TransactionTemplate transactions;
  private final JsonMapper json;
  private final IdempotencyProperties properties;

  IdempotencyService(
      IdempotencyRepository keys,
      TransactionTemplate transactions,
      JsonMapper json,
      IdempotencyProperties properties) {
    this.keys = keys;
    this.transactions = transactions;
    this.json = json;
    this.properties = properties;
  }

  /**
   * @param route the method and concrete path, e.g. {@code POST /api/v1/transfers}
   * @param request the parsed, validated request body; its canonical JSON is part of the
   *     fingerprint, so formatting differences don't matter but any changed value does
   * @param operation the money operation; joins this transaction
   */
  public <T> IdempotentResult<T> execute(
      UUID userId,
      String key,
      String route,
      Object request,
      HttpStatus successStatus,
      Class<T> responseType,
      Supplier<T> operation) {
    String fingerprint = sha256Hex(route + "\n" + json.writeValueAsString(request));
    try {
      return Objects.requireNonNull(
          transactions.execute(status -> {
            if (!keys.tryLock(lockKey(userId, key))) {
              throw inUse();
            }
            var stored = keys.find(userId, key);
            if (stored.isPresent()) {
              if (!stored.get().requestHash().equals(fingerprint)) {
                throw new ApiException(
                    ErrorCode.IDEMPOTENCY_KEY_REUSED,
                    "This Idempotency-Key was already used for a different request");
              }
              return new IdempotentResult<>(
                  json.readValue(stored.get().responseBody(), responseType), true);
            }
            keys.deleteIfExpired(userId, key);
            T result = operation.get();
            keys.insert(
                userId,
                key,
                fingerprint,
                successStatus.value(),
                json.writeValueAsString(result),
                properties.ttl());
            return new IdempotentResult<>(result, false);
          }));
    } catch (DuplicateKeyException e) {
      if (!String.valueOf(e.getMessage()).contains("idempotency_keys_pkey")) {
        throw e;
      }
      // Two requests with the same key both got past the lock (not expected); the loser's whole
      // transaction, including its money movement, has been rolled back.
      throw inUse();
    }
  }

  /** 64-bit advisory-lock id for (user, key): the first 8 bytes of a SHA-256 over both. */
  static long lockKey(UUID userId, String key) {
    byte[] digest = sha256(userId + ":" + key);
    return ByteBuffer.wrap(digest, 0, Long.BYTES).getLong();
  }

  private static ApiException inUse() {
    return new ApiException(
        ErrorCode.IDEMPOTENCY_KEY_IN_USE,
        "A request with this Idempotency-Key is still being processed; retry shortly");
  }

  private static String sha256Hex(String value) {
    return HexFormat.of().formatHex(sha256(value));
  }

  private static byte[] sha256(String value) {
    try {
      return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 is always available", e);
    }
  }
}
