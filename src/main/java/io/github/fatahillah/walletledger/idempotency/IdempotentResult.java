package io.github.fatahillah.walletledger.idempotency;

import java.net.URI;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

/**
 * The outcome of an idempotent call: either freshly executed or replayed from the stored result.
 * Replays carry {@code Idempotent-Replayed: true} and are otherwise identical to the original.
 */
public record IdempotentResult<T>(T body, boolean replayed) {

  public static final String REPLAYED_HEADER = "Idempotent-Replayed";

  public ResponseEntity<T> toResponse(HttpStatus status, @Nullable URI location) {
    var builder = ResponseEntity.status(status);
    if (location != null) {
      builder.location(location);
    }
    if (replayed) {
      builder.header(REPLAYED_HEADER, "true");
    }
    return builder.body(body);
  }
}
