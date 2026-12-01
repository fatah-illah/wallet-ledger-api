package io.github.fatahillah.walletledger.ledger;

import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;

/**
 * Posting rules checked in code before anything touches the database. The database checks the same
 * invariants again (V3__ledger.sql), so a bug here still cannot store a broken journal.
 */
final class JournalRules {

  static final int MAX_DESCRIPTION_LENGTH = 140;

  /**
   * The order accounts are locked in. It matches PostgreSQL's ordering of {@code uuid} (unsigned,
   * byte by byte); {@link UUID#compareTo} compares signed longs and would disagree for ids whose
   * first bit is set.
   */
  static final Comparator<UUID> LOCK_ORDER =
      (a, b) -> {
        int high = Long.compareUnsigned(a.getMostSignificantBits(), b.getMostSignificantBits());
        return high != 0
            ? high
            : Long.compareUnsigned(a.getLeastSignificantBits(), b.getLeastSignificantBits());
      };

  private JournalRules() {}

  /**
   * At least two postings, none zero, each account at most once, and an exact sum of 0. The sum
   * uses {@link Math#addExact}: with plain {@code +}, amounts that overflow {@code long} could wrap
   * around to 0 and pass as balanced.
   */
  static void validate(List<Posting> postings) {
    if (postings.size() < 2) {
      throw new LedgerException("A journal needs at least 2 postings, got " + postings.size());
    }
    var accounts = new HashSet<UUID>();
    long sum = 0;
    for (Posting posting : postings) {
      if (posting.amount() == 0) {
        throw new LedgerException("Posting amounts must not be 0");
      }
      if (!accounts.add(posting.accountId())) {
        throw new LedgerException("Account " + posting.accountId() + " appears twice in a journal");
      }
      try {
        sum = Math.addExact(sum, posting.amount());
      } catch (ArithmeticException e) {
        throw new LedgerException("Journal amounts overflow");
      }
    }
    if (sum != 0) {
      throw new LedgerException("Journal is unbalanced: postings sum to " + sum + ", not 0");
    }
  }

  static void validateDescription(String description) {
    if (description.isBlank() || description.length() > MAX_DESCRIPTION_LENGTH) {
      throw new LedgerException(
          "Journal description must be 1-" + MAX_DESCRIPTION_LENGTH + " characters");
    }
  }
}
