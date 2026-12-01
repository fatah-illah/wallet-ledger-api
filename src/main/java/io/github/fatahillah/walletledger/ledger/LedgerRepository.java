package io.github.fatahillah.walletledger.ledger;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * Plain SQL for the ledger. Balances are written by a database trigger, so there are no JPA
 * entities here that could hold a stale balance or try to write one.
 */
@Repository
class LedgerRepository {

  private static final String ACCOUNT_COLUMNS =
      "id, type, code, currency, balance, allow_negative, created_at";

  private static final RowMapper<LedgerAccount> ACCOUNT =
      (rs, i) ->
          new LedgerAccount(
              rs.getObject("id", UUID.class),
              AccountType.valueOf(rs.getString("type")),
              rs.getString("code"),
              rs.getString("currency"),
              rs.getLong("balance"),
              rs.getBoolean("allow_negative"),
              instant(rs, "created_at"));

  private static final RowMapper<Journal.Entry> ENTRY =
      (rs, i) ->
          new Journal.Entry(
              rs.getObject("id", UUID.class),
              rs.getObject("account_id", UUID.class),
              rs.getLong("amount"));

  private final JdbcClient jdbc;

  LedgerRepository(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  UUID insertAccount(AccountType type) {
    return jdbc.sql("INSERT INTO ledger_accounts (type) VALUES (:type) RETURNING id")
        .param("type", type.name())
        .query(UUID.class)
        .single();
  }

  Optional<LedgerAccount> findAccount(UUID id) {
    return jdbc.sql("SELECT " + ACCOUNT_COLUMNS + " FROM ledger_accounts WHERE id = :id")
        .param("id", id)
        .query(ACCOUNT)
        .optional();
  }

  Map<UUID, Long> findBalances(Collection<UUID> ids) {
    if (ids.isEmpty()) {
      return Map.of();
    }
    var balances = new HashMap<UUID, Long>();
    jdbc.sql("SELECT id, balance FROM ledger_accounts WHERE id IN (:ids)")
        .param("ids", ids)
        .query(rs -> {
          balances.put(rs.getObject("id", UUID.class), rs.getLong("balance"));
        });
    return balances;
  }

  Optional<LedgerAccount> findAccountByCode(String code) {
    return jdbc.sql("SELECT " + ACCOUNT_COLUMNS + " FROM ledger_accounts WHERE code = :code")
        .param("code", code)
        .query(ACCOUNT)
        .optional();
  }

  /**
   * Row lock held until the transaction ends; the returned balance is the current one. Goes through
   * {@code ledger_lock_account} (V4) because the app role has no UPDATE privilege, which a plain
   * {@code SELECT ... FOR UPDATE} would need.
   */
  Optional<LedgerAccount> lockAccount(UUID id) {
    return jdbc.sql("SELECT " + ACCOUNT_COLUMNS + " FROM ledger_lock_account(:id)")
        .param("id", id)
        .query(ACCOUNT)
        .optional();
  }

  UUID insertJournal(JournalType type, @Nullable UUID reversesId, String description) {
    return jdbc.sql(
            """
            INSERT INTO journal_transactions (type, reverses_id, description)
            VALUES (:type, :reversesId, :description)
            RETURNING id\
            """)
        .param("type", type.name())
        .param("reversesId", reversesId)
        .param("description", description)
        .query(UUID.class)
        .single();
  }

  void insertEntry(UUID journalId, Posting posting) {
    jdbc.sql(
            """
            INSERT INTO ledger_entries (journal_id, account_id, amount)
            VALUES (:journalId, :accountId, :amount)\
            """)
        .param("journalId", journalId)
        .param("accountId", posting.accountId())
        .param("amount", posting.amount())
        .update();
  }

  Optional<Journal> findJournal(UUID id) {
    return jdbc.sql(
            """
            SELECT id, type, reverses_id, description, created_at
            FROM journal_transactions WHERE id = :id\
            """)
        .param("id", id)
        .query((rs, i) ->
            new Journal(
                rs.getObject("id", UUID.class),
                JournalType.valueOf(rs.getString("type")),
                rs.getObject("reverses_id", UUID.class),
                rs.getString("description"),
                instant(rs, "created_at"),
                findEntries(id)))
        .optional();
  }

  boolean isReversed(UUID journalId) {
    return jdbc.sql("SELECT EXISTS (SELECT 1 FROM journal_transactions WHERE reverses_id = :id)")
        .param("id", journalId)
        .query(Boolean.class)
        .single();
  }

  private List<Journal.Entry> findEntries(UUID journalId) {
    return jdbc.sql(
            "SELECT id, account_id, amount FROM ledger_entries WHERE journal_id = :id ORDER BY id")
        .param("id", journalId)
        .query(ENTRY)
        .list();
  }

  private static Instant instant(ResultSet rs, String column) throws SQLException {
    return rs.getObject(column, OffsetDateTime.class).toInstant();
  }
}
