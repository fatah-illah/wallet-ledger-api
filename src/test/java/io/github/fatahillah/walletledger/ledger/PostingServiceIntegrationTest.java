package io.github.fatahillah.walletledger.ledger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import io.github.fatahillah.walletledger.common.error.ApiException;
import io.github.fatahillah.walletledger.common.error.ErrorCode;
import io.github.fatahillah.walletledger.support.IntegrationTest;
import io.github.fatahillah.walletledger.support.OwnerDatabase;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

@IntegrationTest
class PostingServiceIntegrationTest {

  @Autowired PostingService posting;
  @Autowired LedgerAccountService accounts;
  @Autowired ReconciliationService reconciliation;
  @Autowired LedgerRepository repository;
  @Autowired JdbcTemplate jdbc;
  @Autowired OwnerDatabase owner;

  @Test
  void systemClearingAccountExistsAndMayGoNegative() {
    LedgerAccount clearing = accounts.get(SystemAccount.TOPUP_CLEARING);
    assertThat(clearing.type()).isEqualTo(AccountType.SYSTEM);
    assertThat(clearing.code()).isEqualTo("SYS_TOPUP_CLEARING");
    assertThat(clearing.currency()).isEqualTo("IDR");
    assertThat(clearing.allowNegative()).isTrue();
  }

  @Test
  void newWalletAccountStartsAtZeroAndMayNotGoNegative() {
    LedgerAccount wallet = accounts.openWalletAccount();
    assertThat(wallet.type()).isEqualTo(AccountType.WALLET);
    assertThat(wallet.code()).isNull();
    assertThat(wallet.balance()).isZero();
    assertThat(wallet.allowNegative()).isFalse();
  }

  @Test
  void topUpMovesMoneyFromClearingToTheWallet() {
    LedgerAccount wallet = accounts.openWalletAccount();
    long clearingBefore = clearingBalance();

    Journal journal = topUp(wallet.id(), 150_000);

    assertThat(journal.type()).isEqualTo(JournalType.TOPUP);
    assertThat(journal.reversesId()).isNull();
    assertThat(journal.entries()).hasSize(2);
    assertThat(journal.entries().stream().mapToLong(Journal.Entry::amount).sum()).isZero();
    assertThat(balance(wallet.id())).isEqualTo(150_000);
    assertThat(clearingBalance()).isEqualTo(clearingBefore - 150_000);
  }

  @Test
  void transferCanSplitAcrossSeveralAccounts() {
    LedgerAccount from = funded(10_000);
    LedgerAccount to1 = accounts.openWalletAccount();
    LedgerAccount to2 = accounts.openWalletAccount();

    posting.post(
        JournalType.TRANSFER,
        "Split",
        List.of(
            new Posting(from.id(), -10_000),
            new Posting(to1.id(), 7_500),
            new Posting(to2.id(), 2_500)));

    assertThat(balance(from.id())).isZero();
    assertThat(balance(to1.id())).isEqualTo(7_500);
    assertThat(balance(to2.id())).isEqualTo(2_500);
  }

  @Test
  void unbalancedJournalIsRejectedBeforeAnythingIsWritten() {
    LedgerAccount from = funded(1_000);
    LedgerAccount to = accounts.openWalletAccount();
    long journalsBefore = journalCount();

    assertThatThrownBy(() ->
            posting.post(
                JournalType.TRANSFER,
                "Unbalanced",
                List.of(new Posting(from.id(), -1_000), new Posting(to.id(), 1_001))))
        .isInstanceOf(LedgerException.class)
        .hasMessageContaining("unbalanced");

    assertThat(journalCount()).isEqualTo(journalsBefore);
    assertThat(balance(from.id())).isEqualTo(1_000);
    assertThat(balance(to.id())).isZero();
  }

  @Test
  void insufficientFundsIsRejectedAndNothingIsWritten() {
    LedgerAccount from = funded(100);
    LedgerAccount to = accounts.openWalletAccount();
    long journalsBefore = journalCount();

    assertThatThrownBy(() -> transfer(from.id(), to.id(), 101))
        .isInstanceOfSatisfying(
            ApiException.class, e -> assertThat(e.code()).isEqualTo(ErrorCode.INSUFFICIENT_FUNDS));

    assertThat(journalCount()).isEqualTo(journalsBefore);
    assertThat(balance(from.id())).isEqualTo(100);
    assertThat(balance(to.id())).isZero();

    transfer(from.id(), to.id(), 100); // spending exactly the balance is fine
    assertThat(balance(from.id())).isZero();
  }

  @Test
  void unknownAccountIsRejected() {
    LedgerAccount wallet = accounts.openWalletAccount();
    long journalsBefore = journalCount();

    assertThatThrownBy(() -> transfer(UUID.randomUUID(), wallet.id(), 1))
        .isInstanceOf(LedgerException.class)
        .hasMessageContaining("does not exist");
    assertThat(journalCount()).isEqualTo(journalsBefore);
  }

  @Test
  void reversalPostsOppositeEntriesAndLeavesTheOriginalUntouched() {
    LedgerAccount wallet = accounts.openWalletAccount();
    long clearingBefore = clearingBalance();
    Journal original = topUp(wallet.id(), 20_000);

    Journal reversal = posting.reverse(original.id(), "Reverse mistaken top-up");

    assertThat(reversal.type()).isEqualTo(JournalType.REVERSAL);
    assertThat(reversal.reversesId()).isEqualTo(original.id());
    assertThat(reversal.entries())
        .extracting(Journal.Entry::accountId, Journal.Entry::amount)
        .containsExactlyInAnyOrderElementsOf(
            original.entries().stream().map(e -> tuple(e.accountId(), -e.amount())).toList());
    assertThat(balance(wallet.id())).isZero();
    assertThat(clearingBalance()).isEqualTo(clearingBefore);

    // The original journal and its entries are still there, unchanged.
    assertThat(reread(original.id())).isEqualTo(original);
  }

  @Test
  void aJournalCanBeReversedOnlyOnceAndAReversalCannotBeReversed() {
    Journal original = topUp(accounts.openWalletAccount().id(), 5_000);
    Journal reversal = posting.reverse(original.id(), "First reversal");

    assertThatThrownBy(() -> posting.reverse(original.id(), "Second reversal"))
        .isInstanceOf(LedgerException.class)
        .hasMessageContaining("already been reversed");
    assertThatThrownBy(() -> posting.reverse(reversal.id(), "Reverse the reversal"))
        .isInstanceOf(LedgerException.class)
        .hasMessageContaining("cannot be reversed");
    assertThatThrownBy(() ->
            posting.post(
                JournalType.REVERSAL,
                "Hand-made reversal",
                List.of(new Posting(UUID.randomUUID(), 1), new Posting(UUID.randomUUID(), -1))))
        .isInstanceOf(LedgerException.class);
  }

  @Test
  void reversalOfMoneyAlreadySpentIsRejected() {
    LedgerAccount a = accounts.openWalletAccount();
    LedgerAccount b = accounts.openWalletAccount();
    Journal topUp = topUp(a.id(), 300);
    transfer(a.id(), b.id(), 300);

    assertThatThrownBy(() -> posting.reverse(topUp.id(), "Too late"))
        .isInstanceOfSatisfying(
            ApiException.class, e -> assertThat(e.code()).isEqualTo(ErrorCode.INSUFFICIENT_FUNDS));
    assertThat(balance(a.id())).isZero();
    assertThat(balance(b.id())).isEqualTo(300);
  }

  @Test
  void reconciliationIsBalancedAfterPostings() {
    LedgerAccount a = funded(9_000);
    LedgerAccount b = accounts.openWalletAccount();
    transfer(a.id(), b.id(), 4_000);

    ReconciliationReport report = reconciliation.run();

    assertThat(report.mismatchedAccounts()).isEmpty();
    assertThat(report.totalBalance()).isZero();
    assertThat(report.unbalancedJournals()).isZero();
    assertThat(report.balanced()).isTrue();
  }

  @Test
  void reconciliationDetectsAStoredBalanceThatDriftedFromItsEntries() {
    LedgerAccount wallet = funded(1_000);

    // Simulate corruption only the owner role can cause (the app role can't disable triggers),
    // then undo it so the shared database stays consistent for the other tests.
    shiftStoredBalance(wallet.id(), 1);
    try {
      ReconciliationReport report = reconciliation.run();

      assertThat(report.balanced()).isFalse();
      assertThat(report.mismatchedAccounts())
          .containsExactly(new ReconciliationReport.AccountMismatch(wallet.id(), 1_001, 1_000));
      assertThat(report.totalBalance()).isEqualTo(1);
    } finally {
      shiftStoredBalance(wallet.id(), -1);
    }

    assertThat(balance(wallet.id())).isEqualTo(1_000);
    assertThat(reconciliation.run().balanced()).isTrue();
  }

  private void shiftStoredBalance(UUID accountId, long delta) {
    owner.inTransaction(ownerJdbc -> {
      ownerJdbc.execute("ALTER TABLE ledger_accounts DISABLE TRIGGER ledger_accounts_guard");
      ownerJdbc.update(
          "UPDATE ledger_accounts SET balance = balance + ? WHERE id = ?", delta, accountId);
      ownerJdbc.execute("ALTER TABLE ledger_accounts ENABLE TRIGGER ledger_accounts_guard");
    });
  }

  private LedgerAccount funded(long amount) {
    LedgerAccount wallet = accounts.openWalletAccount();
    topUp(wallet.id(), amount);
    return wallet;
  }

  private Journal topUp(UUID walletAccountId, long amount) {
    UUID clearing = accounts.get(SystemAccount.TOPUP_CLEARING).id();
    return posting.post(
        JournalType.TOPUP,
        "Top-up",
        List.of(new Posting(clearing, -amount), new Posting(walletAccountId, amount)));
  }

  private Journal transfer(UUID from, UUID to, long amount) {
    return posting.post(
        JournalType.TRANSFER,
        "Transfer",
        List.of(new Posting(from, -amount), new Posting(to, amount)));
  }

  private Journal reread(UUID journalId) {
    return repository.findJournal(journalId).orElseThrow();
  }

  private long balance(UUID accountId) {
    return accounts.get(accountId).balance();
  }

  private long clearingBalance() {
    return accounts.get(SystemAccount.TOPUP_CLEARING).balance();
  }

  private long journalCount() {
    Long n = jdbc.queryForObject("SELECT count(*) FROM journal_transactions", Long.class);
    return n == null ? 0 : n;
  }
}
