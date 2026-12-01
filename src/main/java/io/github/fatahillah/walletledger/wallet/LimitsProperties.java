package io.github.fatahillah.walletledger.wallet;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** Per-operation amount limits in whole rupiah ({@code app.limits.*}). */
@ConfigurationProperties("app.limits")
public record LimitsProperties(long maxTopUpAmount) {

  public LimitsProperties {
    if (maxTopUpAmount <= 0) {
      throw new IllegalArgumentException("app.limits.max-top-up-amount must be positive");
    }
  }
}
