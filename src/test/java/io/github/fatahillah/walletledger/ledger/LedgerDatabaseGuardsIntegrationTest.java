package io.github.fatahillah.walletledger.ledger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.fatahillah.walletledger.support.IntegrationTest;
import io.github.fatahillah.walletledger.support.OwnerDatabase;
import java.util.List;
import java.util.UUID;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * The ledger rules hold even when application code is bypassed: every statement here is raw SQL run
 * as the database OWNER, the most privileged role short of disabling the triggers. The app's own
 * role can't even attempt most of these (see AppDatabaseRoleIntegrationTest).
 */
@IntegrationTest
class LedgerDatabaseGuardsIntegrationTest {

  @Autowired PostingService posting;
  @Autowired LedgerAccountService accounts;
  @Autowired ReconciliationService reconciliation;
  @Autowired OwnerDatabase owner;

  JdbcTemplate jdbc;
  UUID clearing;
  UUID wallet;
  Journal topUp;

  @BeforeEach
  void setUp() {
    jdbc = owner.jdbc();
    clearing = accounts.get(SystemAccount.TOPUP_CLEARING).id();
    wallet = accounts.openWalletAccount().id();
    topUp =
        posting.post(
            JournalType.TOPUP,
            "Top-up",
            List.of(new Posting(clearing, -5_000), new Posting(wallet, 5_000)));
  }

  // ---- append-only ----------------------------------------------------------------------------

  @Test
  void updatingAnEntryIsRejected() {
    assertRejected(
        () -> jdbc.update("UPDATE ledger_entries SET amount = 1 WHERE journal_id = ?", topUp.id()),
        "ledger_entries is append-only: UPDATE is not allowed");
    assertThat(balance(wallet)).isEqualTo(5_000);
  }

  @Test
  void deletingAnEntryIsRejected() {
    assertRejected(
        () -> jdbc.update("DELETE FROM ledger_entries WHERE journal_id = ?", topUp.id()),
        "ledger_entries is append-only: DELETE is not allowed");
  }

  @Test
  void truncatingTheLedgerIsRejected() {
    assertRejected(
        () -> jdbc.execute("TRUNCATE ledger_entries"),
        "ledger_entries is append-only: TRUNCATE is not allowed");
    assertThat(entryCount(topUp.id())).isEqualTo(2);
  }

  @Test
  void updatingOrDeletingAJournalIsRejected() {
    assertRejected(
        () ->
            jdbc.update(
                "UPDATE journal_transactions SET description = 'edited' WHERE id = ?", topUp.id()),
        "journal_transactions is append-only: UPDATE is not allowed");
    assertRejected(
        () -> jdbc.update("DELETE FROM journal_transactions WHERE id = ?", topUp.id()),
        "journal_transactions is append-only: DELETE is not allowed");
  }

  // ---- balanced journals (deferred check at COMMIT) -------------------------------------------

  @Test
  void unbalancedJournalCannotBeCommitted() {
    String description = "unbalanced-" + UUID.randomUUID();
    assertRejected(
        () ->
            inTransaction(() -> {
              UUID journal = insertJournal(description);
              insertEntry(journal, clearing, -100);
              insertEntry(journal, wallet, 99);
            }),
        "is unbalanced: 2 entries summing to -1");
    assertThat(journalExists(description)).isFalse();
    assertThat(balance(wallet)).isEqualTo(5_000);
  }

  @Test
  void journalWithOneOrNoEntriesCannotBeCommitted() {
    assertRejected(
        () -> inTransaction(() -> insertEntry(insertJournal("one entry"), wallet, 1)),
        "is unbalanced: 1 entries");
    assertRejected(
        () -> inTransaction(() -> insertJournal("no entries")), "is unbalanced: 0 entries");
  }

  @Test
  void balancedEntriesCannotBeAddedToAnOldJournal() {
    assertRejected(
        () ->
            inTransaction(() -> {
              insertEntry(topUp.id(), clearing, -1); // would still sum to 0
              insertEntry(topUp.id(), accounts.openWalletAccount().id(), 1);
            }),
        "only be added to a journal created in the same transaction");
    assertThat(entryCount(topUp.id())).isEqualTo(2);
  }

  @Test
  void balancedJournalWrittenWithRawSqlIsAcceptedAndUpdatesBalances() {
    UUID other = accounts.openWalletAccount().id();
    inTransaction(() -> {
      UUID journal = insertJournal("raw transfer");
      insertEntry(journal, wallet, -1_500);
      insertEntry(journal, other, 1_500);
    });
    assertThat(balance(wallet)).isEqualTo(3_500);
    assertThat(balance(other)).isEqualTo(1_500);
  }

  // ---- stored balances -----------------------------------------------------------------------

  @Test
  void balanceCannotBeWrittenDirectly() {
    assertRejected(
        () -> jdbc.update("UPDATE ledger_accounts SET balance = 1000000 WHERE id = ?", wallet),
        "ledger_accounts can only change by posting ledger entries");
    assertThat(balance(wallet)).isEqualTo(5_000);
  }

  @Test
  void accountCannotBeOpenedWithMoneyOrDeleted() {
    assertRejected(
        () -> jdbc.update("INSERT INTO ledger_accounts (type, balance) VALUES ('WALLET', 1000)"),
        "must be opened with balance 0");
    assertRejected(
        () -> jdbc.update("DELETE FROM ledger_accounts WHERE id = ?", wallet), "cannot be removed");
  }

  @Test
  void walletAccountCannotGoNegativeEvenWithABalancedJournal() {
    assertRejected(
        () ->
            inTransaction(() -> {
              UUID journal = insertJournal("overdraw");
              insertEntry(journal, wallet, -5_001);
              insertEntry(journal, clearing, 5_001);
            }),
        "ledger_accounts_balance_check");
    assertThat(balance(wallet)).isEqualTo(5_000);
  }

  @Test
  void ledgerStillReconcilesAfterAllRejectedWrites() {
    assertThat(reconciliation.run().balanced()).isTrue();
  }

  // ---- helpers --------------------------------------------------------------------------------

  private static void assertRejected(ThrowingCallable statement, String reason) {
    assertThatThrownBy(statement).rootCause().hasMessageContaining(reason);
  }

  private void inTransaction(Runnable work) {
    owner.inTransaction(ownerJdbc -> work.run());
  }

  private UUID insertJournal(String description) {
    return jdbc.queryForObject(
        "INSERT INTO journal_transactions (type, description) VALUES ('TRANSFER', ?) RETURNING id",
        UUID.class,
        description);
  }

  private void insertEntry(UUID journal, UUID account, long amount) {
    jdbc.update(
        "INSERT INTO ledger_entries (journal_id, account_id, amount) VALUES (?, ?, ?)",
        journal,
        account,
        amount);
  }

  private long balance(UUID account) {
    return accounts.get(account).balance();
  }

  private long entryCount(UUID journal) {
    Long n =
        jdbc.queryForObject(
            "SELECT count(*) FROM ledger_entries WHERE journal_id = ?", Long.class, journal);
    return n == null ? 0 : n;
  }

  private boolean journalExists(String description) {
    return Boolean.TRUE.equals(
        jdbc.queryForObject(
            "SELECT EXISTS (SELECT 1 FROM journal_transactions WHERE description = ?)",
            Boolean.class,
            description));
  }
}
