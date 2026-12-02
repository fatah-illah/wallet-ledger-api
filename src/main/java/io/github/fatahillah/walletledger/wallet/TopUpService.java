package io.github.fatahillah.walletledger.wallet;

import io.github.fatahillah.walletledger.common.error.ApiException;
import io.github.fatahillah.walletledger.common.error.ErrorCode;
import io.github.fatahillah.walletledger.ledger.Journal;
import io.github.fatahillah.walletledger.ledger.JournalType;
import io.github.fatahillah.walletledger.ledger.LedgerAccountService;
import io.github.fatahillah.walletledger.ledger.Posting;
import io.github.fatahillah.walletledger.ledger.PostingService;
import io.github.fatahillah.walletledger.ledger.SystemAccount;
import io.github.fatahillah.walletledger.outbox.OutboxEvents;
import java.util.List;
import java.util.UUID;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Adds money to a wallet. There is no payment gateway: the money comes from the system account
 * {@code SYS_TOPUP_CLEARING}, which goes negative by the total ever topped up, so all balances
 * still sum to 0.
 */
@Service
@EnableConfigurationProperties(LimitsProperties.class)
public class TopUpService {

  private final WalletService wallets;
  private final LedgerAccountService ledgerAccounts;
  private final PostingService posting;
  private final LimitsProperties limits;
  private final OutboxEvents outbox;

  TopUpService(
      WalletService wallets,
      LedgerAccountService ledgerAccounts,
      PostingService posting,
      LimitsProperties limits,
      OutboxEvents outbox) {
    this.wallets = wallets;
    this.ledgerAccounts = ledgerAccounts;
    this.posting = posting;
    this.limits = limits;
    this.outbox = outbox;
  }

  /**
   * @throws ApiException 404 if the wallet doesn't exist or isn't the caller's (checked before
   *     anything else, so the limit error can't be used to probe ids); {@link
   *     ErrorCode#AMOUNT_LIMIT_EXCEEDED} above the configured maximum; {@link
   *     ErrorCode#WALLET_FROZEN} if the wallet is frozen
   */
  @Transactional
  public TopUpResponse topUp(UUID walletId, UUID ownerId, long amount) {
    Wallet wallet = wallets.get(walletId, ownerId);
    if (amount <= 0) {
      throw new IllegalArgumentException("amount must be positive"); // the request already checks
    }
    if (amount > limits.maxTopUpAmount()) {
      throw new ApiException(
          ErrorCode.AMOUNT_LIMIT_EXCEEDED,
          "A top-up can be at most " + limits.maxTopUpAmount() + " IDR");
    }

    // Same lock order as transfers: the wallet row (FOR SHARE) first, then the ledger accounts.
    // A freeze waits for this top-up, and a top-up that starts after a freeze sees FROZEN.
    if (wallets.lockForPosting(wallet.id()).status() == WalletStatus.FROZEN) {
      throw new ApiException(
          ErrorCode.WALLET_FROZEN, "Your wallet is frozen and cannot receive top-ups");
    }

    UUID clearing = ledgerAccounts.get(SystemAccount.TOPUP_CLEARING).id();
    Journal journal =
        posting.post(
            JournalType.TOPUP,
            "Top-up to wallet " + wallet.walletNumber(),
            List.of(new Posting(clearing, -amount), new Posting(wallet.ledgerAccountId(), amount)));
    // Same transaction: the event commits or rolls back with the money.
    outbox.topUpCompleted(journal.id());

    long balance = ledgerAccounts.get(wallet.ledgerAccountId()).balance();
    return new TopUpResponse(journal.id(), wallet.id(), amount, balance, journal.createdAt());
  }
}
