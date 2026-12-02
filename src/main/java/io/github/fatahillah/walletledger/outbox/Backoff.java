package io.github.fatahillah.walletledger.outbox;

import java.time.Duration;

/** Exponential backoff: {@code initial × 2^(failures − 1)}, capped at {@code max}. */
record Backoff(Duration initial, Duration max) {

  /**
   * @param failures consecutive failures so far, at least 1
   */
  Duration delay(int failures) {
    if (failures < 1) {
      throw new IllegalArgumentException("failures must be at least 1");
    }
    int doublings = Math.min(failures - 1, 30); // 2^30 × any positive initial exceeds any sane max
    Duration delay = initial.multipliedBy(1L << doublings);
    return delay.compareTo(max) > 0 ? max : delay;
  }
}
