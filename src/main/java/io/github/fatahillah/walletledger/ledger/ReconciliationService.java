package io.github.fatahillah.walletledger.ledger;

import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Recomputes every balance from the entries and compares. The database rules should make a mismatch
 * impossible; this is the independent check that proves it (exposed to admins in a later step).
 */
@Service
public class ReconciliationService {

  private final JdbcClient jdbc;

  ReconciliationService(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  /** Runs in one REPEATABLE READ snapshot so concurrent postings can't skew the totals. */
  @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
  public ReconciliationReport run() {
    var mismatches =
        jdbc.sql(
                """
                SELECT a.id, a.balance, coalesce(sum(e.amount), 0)::bigint AS entries_sum
                FROM ledger_accounts a
                LEFT JOIN ledger_entries e ON e.account_id = a.id
                GROUP BY a.id, a.balance
                HAVING a.balance <> coalesce(sum(e.amount), 0)
                ORDER BY a.id\
                """)
            .query((rs, i) ->
                new ReconciliationReport.AccountMismatch(
                    rs.getObject("id", UUID.class),
                    rs.getLong("balance"),
                    rs.getLong("entries_sum")))
            .list();
    long total =
        jdbc.sql("SELECT coalesce(sum(balance), 0)::bigint FROM ledger_accounts")
            .query(Long.class)
            .single();
    long unbalancedJournals =
        jdbc.sql(
                """
                SELECT count(*) FROM (
                  SELECT j.id
                  FROM journal_transactions j
                  LEFT JOIN ledger_entries e ON e.journal_id = j.id
                  GROUP BY j.id
                  HAVING count(e.id) < 2 OR coalesce(sum(e.amount), 0) <> 0
                ) unbalanced\
                """)
            .query(Long.class)
            .single();
    return new ReconciliationReport(mismatches, total, unbalancedJournals);
  }
}
