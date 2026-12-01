package io.github.fatahillah.walletledger.idempotency;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** {@code app.idempotency.ttl}: how long a stored result is replayed (default 24h). */
@ConfigurationProperties("app.idempotency")
public record IdempotencyProperties(Duration ttl) {

  public IdempotencyProperties {
    if (ttl.isNegative() || ttl.isZero() || ttl.toSeconds() < 1) {
      throw new IllegalArgumentException("app.idempotency.ttl must be at least 1 second");
    }
  }
}
