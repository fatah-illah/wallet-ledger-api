package io.github.fatahillah.walletledger.transfer;

import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class TransferRepository {

  private final JdbcClient jdbc;

  TransferRepository(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  void insert(
      UUID journalId, UUID fromWalletId, UUID toWalletId, long amount, @Nullable String note) {
    jdbc.sql(
            """
            INSERT INTO transfers (id, from_wallet_id, to_wallet_id, amount, note)
            VALUES (:id, :from, :to, :amount, :note)\
            """)
        .param("id", journalId)
        .param("from", fromWalletId)
        .param("to", toWalletId)
        .param("amount", amount)
        .param("note", note)
        .update();
  }

  /**
   * The transfer as {@code callerId} may see it, or empty if it doesn't exist or the caller owns
   * neither wallet. The visibility rule is in the WHERE clause, never checked after loading.
   */
  Optional<TransferResponse> findVisibleTo(UUID transferId, UUID callerId) {
    return jdbc.sql(
            """
            SELECT t.id, t.amount, t.note, t.created_at, t.from_wallet_id, t.to_wallet_id,
                   fw.wallet_number AS from_number, fw.owner_id AS from_owner,
                   tw.wallet_number AS to_number
            FROM transfers t
            JOIN wallets fw ON fw.id = t.from_wallet_id
            JOIN wallets tw ON tw.id = t.to_wallet_id
            WHERE t.id = :id AND (fw.owner_id = :caller OR tw.owner_id = :caller)\
            """)
        .param("id", transferId)
        .param("caller", callerId)
        .query((rs, i) -> {
          boolean sent = callerId.equals(rs.getObject("from_owner", UUID.class));
          return new TransferResponse(
              rs.getObject("id", UUID.class),
              sent ? Direction.OUTGOING : Direction.INCOMING,
              rs.getObject(sent ? "from_wallet_id" : "to_wallet_id", UUID.class),
              rs.getString("from_number"),
              rs.getString("to_number"),
              rs.getLong("amount"),
              rs.getString("note"),
              rs.getObject("created_at", OffsetDateTime.class).toInstant());
        })
        .optional();
  }
}
