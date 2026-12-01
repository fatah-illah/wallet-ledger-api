package io.github.fatahillah.walletledger.wallet;

import io.github.fatahillah.walletledger.common.error.ApiException;
import io.github.fatahillah.walletledger.common.error.ErrorCode;
import io.github.fatahillah.walletledger.ledger.LedgerAccountService;
import java.security.SecureRandom;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.random.RandomGenerator;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class WalletService {

  /** Must match {@code wallets_slot_check} in V5__wallets.sql, which is the real limit. */
  public static final int MAX_WALLETS_PER_USER = 5;

  /** Retries cover a concurrent request taking the same slot, or a random number collision. */
  private static final int MAX_ATTEMPTS = 10;

  private final WalletRepository wallets;
  private final LedgerAccountService ledgerAccounts;
  private final RandomGenerator random = new SecureRandom();

  WalletService(WalletRepository wallets, LedgerAccountService ledgerAccounts) {
    this.wallets = wallets;
    this.ledgerAccounts = ledgerAccounts;
  }

  /**
   * Opens a wallet (and its ledger account) in the lowest free slot.
   *
   * @throws ApiException {@link ErrorCode#WALLET_LIMIT_REACHED} if the owner already has the
   *     maximum; nothing is written
   */
  @Transactional
  public Wallet create(UUID ownerId) {
    // Opened once, on the first try that has a free slot, and reused by any retry.
    @Nullable UUID ledgerAccountId = null;
    for (int attempt = 0; attempt < MAX_ATTEMPTS; attempt++) {
      int slot = lowestFreeSlot(ownerId);
      if (ledgerAccountId == null) {
        ledgerAccountId = ledgerAccounts.openWalletAccount().id();
      }
      Optional<Wallet> created =
          wallets.insertIfFree(ownerId, slot, WalletNumber.generate(random), ledgerAccountId);
      if (created.isPresent()) {
        return created.get();
      }
      // Lost the slot to a concurrent request, or the number already exists: look again. Under
      // READ COMMITTED the next query sees the winner's committed row.
    }
    throw new IllegalStateException("Could not allocate a wallet after " + MAX_ATTEMPTS + " tries");
  }

  @Transactional(readOnly = true)
  public List<Wallet> list(UUID ownerId) {
    return wallets.findAllByOwnerId(ownerId);
  }

  /** The owner's wallet, or 404 for a wallet that doesn't exist or belongs to someone else. */
  @Transactional(readOnly = true)
  public Wallet get(UUID walletId, UUID ownerId) {
    return wallets.findByIdAndOwnerId(walletId, ownerId).orElseThrow(ApiException::notFound);
  }

  /** Destination lookup by public number (any owner). For transfers only; never returned as-is. */
  @Transactional(readOnly = true)
  public Optional<Wallet> findByWalletNumber(String walletNumber) {
    return wallets.findByWalletNumber(walletNumber);
  }

  /**
   * Share-locks both wallets of a transfer, in ascending id order, for the rest of the current
   * transaction, and returns their state as of the lock (so a just-committed freeze is seen).
   */
  @Transactional
  public List<Wallet> lockForTransfer(UUID first, UUID second) {
    return wallets.lockShared(List.of(first, second));
  }

  private int lowestFreeSlot(UUID ownerId) {
    var used = new HashSet<>(wallets.usedSlots(ownerId));
    for (int slot = 1; slot <= MAX_WALLETS_PER_USER; slot++) {
      if (!used.contains(slot)) {
        return slot;
      }
    }
    // Thrown inside the transaction, so a ledger account opened in an earlier try is rolled back.
    throw new ApiException(
        ErrorCode.WALLET_LIMIT_REACHED,
        "A user can have at most " + MAX_WALLETS_PER_USER + " wallets");
  }
}
