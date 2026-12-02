package io.github.fatahillah.walletledger.transfer;

import io.github.fatahillah.walletledger.common.error.ApiException;
import io.github.fatahillah.walletledger.common.error.ErrorCode;
import io.github.fatahillah.walletledger.ledger.Journal;
import io.github.fatahillah.walletledger.ledger.JournalType;
import io.github.fatahillah.walletledger.ledger.Posting;
import io.github.fatahillah.walletledger.ledger.PostingService;
import io.github.fatahillah.walletledger.outbox.OutboxEvents;
import io.github.fatahillah.walletledger.wallet.LimitsProperties;
import io.github.fatahillah.walletledger.wallet.Wallet;
import io.github.fatahillah.walletledger.wallet.WalletService;
import io.github.fatahillah.walletledger.wallet.WalletStatus;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class TransferService {

  private final WalletService wallets;
  private final PostingService posting;
  private final TransferRepository transfers;
  private final LimitsProperties limits;
  private final OutboxEvents outbox;

  TransferService(
      WalletService wallets,
      PostingService posting,
      TransferRepository transfers,
      LimitsProperties limits,
      OutboxEvents outbox) {
    this.wallets = wallets;
    this.posting = posting;
    this.transfers = transfers;
    this.limits = limits;
    this.outbox = outbox;
  }

  /**
   * Moves {@code amount} from one of the caller's wallets to the wallet with the given number.
   *
   * <p>Checks, in order: the source is the caller's (404 otherwise, first, so nothing can be probed
   * with someone else's wallet id); the destination exists; it isn't the source; the amount limit;
   * then, under lock, that neither wallet is frozen and the source has the funds.
   *
   * <p>Locks: both wallet rows FOR SHARE in id order, then both ledger accounts in id order (inside
   * PostingService). Every transfer takes them in the same order, so transfers can't deadlock.
   */
  @Transactional
  public TransferResponse transfer(
      UUID callerId, UUID fromWalletId, String toWalletNumber, long amount, @Nullable String note) {
    Wallet from = wallets.get(fromWalletId, callerId);
    Wallet to =
        wallets
            .findByWalletNumber(toWalletNumber)
            .orElseThrow(
                () -> new ApiException(ErrorCode.RECIPIENT_NOT_FOUND, "No wallet has this number"));
    if (from.id().equals(to.id())) {
      throw new ApiException(ErrorCode.SAME_WALLET, "Cannot transfer to the same wallet");
    }
    if (amount > limits.maxTransferAmount()) {
      throw new ApiException(
          ErrorCode.AMOUNT_LIMIT_EXCEEDED,
          "A transfer can be at most " + limits.maxTransferAmount() + " IDR");
    }

    for (Wallet locked : wallets.lockForTransfer(from.id(), to.id())) {
      if (locked.status() == WalletStatus.FROZEN) {
        throw new ApiException(
            ErrorCode.WALLET_FROZEN,
            locked.id().equals(from.id())
                ? "Your wallet is frozen and cannot send transfers"
                : "The destination wallet cannot receive transfers");
      }
    }

    Journal journal =
        posting.post(
            JournalType.TRANSFER,
            "Transfer " + from.walletNumber() + " to " + to.walletNumber(),
            List.of(
                new Posting(from.ledgerAccountId(), -amount),
                new Posting(to.ledgerAccountId(), amount)));
    String storedNote = normalize(note);
    transfers.insert(journal.id(), from.id(), to.id(), amount, storedNote);
    // Same transaction, after the transfer row it is built from: commits or rolls back with it.
    outbox.transferCompleted(journal.id());

    return new TransferResponse(
        journal.id(),
        Direction.OUTGOING,
        from.id(),
        from.walletNumber(),
        to.walletNumber(),
        amount,
        storedNote,
        journal.createdAt());
  }

  /** 404 unless the caller owns the source or the destination wallet. */
  @Transactional(readOnly = true)
  public TransferResponse get(UUID transferId, UUID callerId) {
    return transfers.findVisibleTo(transferId, callerId).orElseThrow(ApiException::notFound);
  }

  private static @Nullable String normalize(@Nullable String note) {
    if (note == null || note.isBlank()) {
      return null;
    }
    return note.strip();
  }
}
