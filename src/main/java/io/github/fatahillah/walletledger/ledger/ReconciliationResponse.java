package io.github.fatahillah.walletledger.ledger;

import java.time.Instant;
import java.util.List;

/** JSON shape of {@link ReconciliationReport}, with {@code balanced} as an explicit field. */
public record ReconciliationResponse(
    boolean balanced,
    Instant checkedAt,
    long accountsChecked,
    long journalsChecked,
    long totalBalance,
    long unbalancedJournals,
    List<ReconciliationReport.AccountMismatch> mismatchedAccounts) {

  static ReconciliationResponse from(ReconciliationReport report) {
    return new ReconciliationResponse(
        report.balanced(),
        report.checkedAt(),
        report.accountsChecked(),
        report.journalsChecked(),
        report.totalBalance(),
        report.unbalancedJournals(),
        report.mismatchedAccounts());
  }
}
