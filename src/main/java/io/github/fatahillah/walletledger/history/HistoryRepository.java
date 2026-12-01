package io.github.fatahillah.walletledger.history;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * Reads a ledger account's entries, newest first, as history items. Keyset pagination on
 * (created_at, id) uses the index ledger_entries_account_idx; entries are append-only, so a page
 * boundary never shifts and no item is repeated or skipped between pages.
 */
@Repository
class HistoryRepository {

  /** Only static fragments are ever concatenated; every value is a bound parameter. */
  private static final String SELECT =
      """
      SELECT e.id AS entry_id, e.journal_id, e.amount, e.created_at, j.type AS journal_type,
             t.note,
             CASE WHEN e.amount < 0 THEN tw.wallet_number ELSE fw.wallet_number END
               AS counterparty_number
      FROM ledger_entries e
      JOIN journal_transactions j ON j.id = e.journal_id
      LEFT JOIN transfers t ON t.id = e.journal_id
      LEFT JOIN wallets fw ON fw.id = t.from_wallet_id
      LEFT JOIN wallets tw ON tw.id = t.to_wallet_id
      WHERE e.account_id = :accountId
      """;

  record Row(UUID entryId, TransactionItem item) {}

  private final JdbcClient jdbc;

  HistoryRepository(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  List<Row> find(
      UUID accountId,
      @Nullable TransactionType type,
      @Nullable Instant from,
      @Nullable Instant to,
      @Nullable Cursor after,
      int limit) {
    var sql = new StringBuilder(SELECT);
    if (type != null) {
      sql.append(
          switch (type) {
            case TOPUP -> " AND j.type = 'TOPUP'";
            case TRANSFER_IN -> " AND j.type = 'TRANSFER' AND e.amount > 0";
            case TRANSFER_OUT -> " AND j.type = 'TRANSFER' AND e.amount < 0";
            case REVERSAL -> " AND j.type = 'REVERSAL'";
          });
    }
    if (from != null) {
      sql.append(" AND e.created_at >= :from");
    }
    if (to != null) {
      sql.append(" AND e.created_at < :to");
    }
    if (after != null) {
      sql.append(" AND (e.created_at, e.id) < (:afterCreatedAt, :afterId)");
    }
    sql.append(" ORDER BY e.created_at DESC, e.id DESC LIMIT :limit");

    var statement = jdbc.sql(sql.toString()).param("accountId", accountId).param("limit", limit);
    if (from != null) {
      statement = statement.param("from", utc(from));
    }
    if (to != null) {
      statement = statement.param("to", utc(to));
    }
    if (after != null) {
      statement =
          statement
              .param("afterCreatedAt", utc(after.createdAt()))
              .param("afterId", after.entryId());
    }
    return statement
        .query((rs, i) -> {
          long amount = rs.getLong("amount");
          return new Row(
              rs.getObject("entry_id", UUID.class),
              new TransactionItem(
                  rs.getObject("journal_id", UUID.class),
                  typeOf(rs.getString("journal_type"), amount),
                  amount,
                  rs.getString("counterparty_number"),
                  rs.getString("note"),
                  rs.getObject("created_at", OffsetDateTime.class).toInstant()));
        })
        .list();
  }

  private static TransactionType typeOf(String journalType, long amount) {
    return switch (journalType) {
      case "TOPUP" -> TransactionType.TOPUP;
      case "TRANSFER" -> amount > 0 ? TransactionType.TRANSFER_IN : TransactionType.TRANSFER_OUT;
      case "REVERSAL" -> TransactionType.REVERSAL;
      default -> throw new IllegalStateException("Unknown journal type " + journalType);
    };
  }

  private static OffsetDateTime utc(Instant instant) {
    return instant.atOffset(ZoneOffset.UTC);
  }
}
