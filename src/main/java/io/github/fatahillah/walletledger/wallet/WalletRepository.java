package io.github.fatahillah.walletledger.wallet;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * Plain SQL, like the ledger. Every read takes the owner id: there is deliberately no lookup by id
 * alone, so code can't load another user's wallet and then forget to check the owner.
 */
@Repository
class WalletRepository {

  private static final String COLUMNS =
      "id, owner_id, slot, wallet_number, ledger_account_id, currency, status, created_at";

  private static final RowMapper<Wallet> WALLET =
      (rs, i) ->
          new Wallet(
              rs.getObject("id", UUID.class),
              rs.getObject("owner_id", UUID.class),
              rs.getInt("slot"),
              rs.getString("wallet_number"),
              rs.getObject("ledger_account_id", UUID.class),
              rs.getString("currency"),
              WalletStatus.valueOf(rs.getString("status")),
              rs.getObject("created_at", OffsetDateTime.class).toInstant());

  private final JdbcClient jdbc;

  WalletRepository(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  List<Integer> usedSlots(UUID ownerId) {
    return jdbc.sql("SELECT slot FROM wallets WHERE owner_id = :ownerId")
        .param("ownerId", ownerId)
        .query(Integer.class)
        .list();
  }

  /**
   * Inserts the wallet, or returns empty if the slot (taken by a concurrent request) or the number
   * (random collision) is already used. ON CONFLICT DO NOTHING keeps the transaction usable, so the
   * caller can simply try again.
   */
  Optional<Wallet> insertIfFree(UUID ownerId, int slot, String walletNumber, UUID ledgerAccountId) {
    return jdbc.sql(
            """
            INSERT INTO wallets (owner_id, slot, wallet_number, ledger_account_id)
            VALUES (:ownerId, :slot, :walletNumber, :ledgerAccountId)
            ON CONFLICT DO NOTHING
            RETURNING %s\
            """
                .formatted(COLUMNS))
        .param("ownerId", ownerId)
        .param("slot", slot)
        .param("walletNumber", walletNumber)
        .param("ledgerAccountId", ledgerAccountId)
        .query(WALLET)
        .optional();
  }

  Optional<Wallet> findByIdAndOwnerId(UUID id, UUID ownerId) {
    return jdbc.sql("SELECT " + COLUMNS + " FROM wallets WHERE id = :id AND owner_id = :ownerId")
        .param("id", id)
        .param("ownerId", ownerId)
        .query(WALLET)
        .optional();
  }

  /**
   * The one lookup without an owner: a transfer addresses its destination by public number. The
   * result is only used internally (its owner and id are never returned to the sender).
   */
  Optional<Wallet> findByWalletNumber(String walletNumber) {
    return jdbc.sql("SELECT " + COLUMNS + " FROM wallets WHERE wallet_number = :number")
        .param("number", walletNumber)
        .query(WALLET)
        .optional();
  }

  /**
   * Share-locks the given wallets until the transaction ends and returns their current state. The
   * rows are locked in ascending id order (the lock is taken on each row as the sorted rows are
   * read), the same order every transfer uses. FOR SHARE: transfers don't block each other here,
   * but a freeze (an UPDATE of status) waits for them, and they wait for it.
   */
  List<Wallet> lockShared(List<UUID> ids) {
    return jdbc.sql("SELECT " + COLUMNS + " FROM wallets WHERE id IN (:ids) ORDER BY id FOR SHARE")
        .param("ids", ids)
        .query(WALLET)
        .list();
  }

  /**
   * Admin-only lookup by id, any owner. Used only behind /api/v1/admin/** (ROLE_ADMIN); user
   * endpoints must keep using {@link #findByIdAndOwnerId}.
   */
  Optional<Wallet> findByIdForAdmin(UUID id) {
    return jdbc.sql("SELECT " + COLUMNS + " FROM wallets WHERE id = :id")
        .param("id", id)
        .query(WALLET)
        .optional();
  }

  /**
   * Sets the status if it differs and returns the updated wallet, or empty if the wallet doesn't
   * exist or already has that status. The UPDATE takes the row lock, so it waits for transfers and
   * top-ups holding FOR SHARE on this wallet, and those that start after it see the new status.
   */
  Optional<Wallet> updateStatus(UUID id, WalletStatus status) {
    return jdbc.sql(
            """
            UPDATE wallets SET status = :status
            WHERE id = :id AND status <> :status
            RETURNING %s\
            """
                .formatted(COLUMNS))
        .param("id", id)
        .param("status", status.name())
        .query(WALLET)
        .optional();
  }

  void insertStatusEvent(UUID walletId, WalletStatus status, UUID changedBy, String reason) {
    jdbc.sql(
            """
            INSERT INTO wallet_status_events (wallet_id, status, changed_by, reason)
            VALUES (:walletId, :status, :changedBy, :reason)\
            """)
        .param("walletId", walletId)
        .param("status", status.name())
        .param("changedBy", changedBy)
        .param("reason", reason)
        .update();
  }

  List<Wallet> findAllByOwnerId(UUID ownerId) {
    return jdbc.sql(
            "SELECT " + COLUMNS + " FROM wallets WHERE owner_id = :ownerId ORDER BY created_at, id")
        .param("ownerId", ownerId)
        .query(WALLET)
        .list();
  }
}
