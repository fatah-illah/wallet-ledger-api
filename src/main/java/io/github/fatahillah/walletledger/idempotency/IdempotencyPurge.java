package io.github.fatahillah.walletledger.idempotency;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * Deletes expired idempotency keys once an hour so the table doesn't grow without bound. Expired
 * keys are already ignored by lookups; this only reclaims space.
 */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
class IdempotencyPurge {

  private static final Logger log = LoggerFactory.getLogger(IdempotencyPurge.class);

  private final IdempotencyRepository keys;

  IdempotencyPurge(IdempotencyRepository keys) {
    this.keys = keys;
  }

  @Scheduled(initialDelayString = "PT1H", fixedDelayString = "PT1H")
  void purgeExpired() {
    int deleted = keys.deleteExpired();
    if (deleted > 0) {
      log.info("Purged {} expired idempotency keys", deleted);
    }
  }
}
