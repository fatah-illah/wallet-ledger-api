package io.github.fatahillah.walletledger.ledger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class JournalRulesTest {

  private final UUID a = UUID.randomUUID();
  private final UUID b = UUID.randomUUID();
  private final UUID c = UUID.randomUUID();

  @Test
  void balancedJournalsAreAccepted() {
    assertThatCode(
            () -> JournalRules.validate(List.of(new Posting(a, -1_000), new Posting(b, 1_000))))
        .doesNotThrowAnyException();
    assertThatCode(() ->
            JournalRules.validate(
                List.of(new Posting(a, -1_000), new Posting(b, 600), new Posting(c, 400))))
        .doesNotThrowAnyException();
  }

  @Test
  void unbalancedJournalIsRejected() {
    assertThatThrownBy(
            () -> JournalRules.validate(List.of(new Posting(a, -1_000), new Posting(b, 999))))
        .isInstanceOf(LedgerException.class)
        .hasMessageContaining("unbalanced")
        .hasMessageContaining("-1");
  }

  @Test
  void fewerThanTwoPostingsAreRejected() {
    assertThatThrownBy(() -> JournalRules.validate(List.of()))
        .isInstanceOf(LedgerException.class)
        .hasMessageContaining("at least 2");
    assertThatThrownBy(() -> JournalRules.validate(List.of(new Posting(a, 0))))
        .isInstanceOf(LedgerException.class);
  }

  @Test
  void zeroAmountIsRejected() {
    assertThatThrownBy(() ->
            JournalRules.validate(
                List.of(new Posting(a, -5), new Posting(b, 5), new Posting(c, 0))))
        .isInstanceOf(LedgerException.class)
        .hasMessageContaining("must not be 0");
  }

  @Test
  void sameAccountTwiceIsRejected() {
    assertThatThrownBy(() ->
            JournalRules.validate(
                List.of(new Posting(a, -5), new Posting(a, 3), new Posting(b, 2))))
        .isInstanceOf(LedgerException.class)
        .hasMessageContaining("appears twice");
  }

  @Test
  void amountsThatWrapAroundToZeroAreRejected() {
    // With plain long addition MAX + MAX + 2 overflows to exactly 0 and would look balanced.
    var wrapping =
        List.of(new Posting(a, Long.MAX_VALUE), new Posting(b, Long.MAX_VALUE), new Posting(c, 2));
    long naiveSum = 0;
    for (Posting p : wrapping) {
      naiveSum += p.amount();
    }
    assertThat(naiveSum).isZero();

    assertThatThrownBy(() -> JournalRules.validate(wrapping))
        .isInstanceOf(LedgerException.class)
        .hasMessageContaining("overflow");
  }

  @Test
  void descriptionMustBePresentAndShort() {
    assertThatCode(() -> JournalRules.validateDescription("Top-up")).doesNotThrowAnyException();
    assertThatThrownBy(() -> JournalRules.validateDescription(" "))
        .isInstanceOf(LedgerException.class);
    assertThatThrownBy(() -> JournalRules.validateDescription("x".repeat(141)))
        .isInstanceOf(LedgerException.class);
  }

  @Test
  void lockOrderMatchesPostgresUuidOrderNotUuidCompareTo() {
    var low = UUID.fromString("00000000-0000-7000-8000-000000000000");
    var high = UUID.fromString("ff000000-0000-7000-8000-000000000000");

    // UUID.compareTo uses signed longs, so it puts 'ff…' first; PostgreSQL puts it last.
    assertThat(high.compareTo(low)).isNegative();
    assertThat(JournalRules.LOCK_ORDER.compare(high, low)).isPositive();

    var ids = new ArrayList<>(List.of(high, low));
    ids.sort(JournalRules.LOCK_ORDER);
    assertThat(ids).containsExactly(low, high);
  }
}
