package io.github.fatahillah.walletledger.ledger;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Result of checking the ledger against itself. {@link #balanced()} is true only when every stored
 * balance equals the sum of its account's entries, all balances sum to 0, and every journal sums to
 * 0 with at least 2 entries. The counts show how much was checked.
 */
public record ReconciliationReport(
    Instant checkedAt,
    long accountsChecked,
    long journalsChecked,
    List<AccountMismatch> mismatchedAccounts,
    long totalBalance,
    long unbalancedJournals) {

  public ReconciliationReport {
    mismatchedAccounts = List.copyOf(mismatchedAccounts);
  }

  public boolean balanced() {
    return mismatchedAccounts.isEmpty() && totalBalance == 0 && unbalancedJournals == 0;
  }

  public record AccountMismatch(UUID accountId, long storedBalance, long entriesSum) {}
}
