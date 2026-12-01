package io.github.fatahillah.walletledger.history;

import io.github.fatahillah.walletledger.common.error.ApiException;
import io.github.fatahillah.walletledger.common.error.ErrorCode;
import io.github.fatahillah.walletledger.wallet.Wallet;
import io.github.fatahillah.walletledger.wallet.WalletService;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class HistoryService {

  public static final int DEFAULT_LIMIT = 20;
  public static final int MAX_LIMIT = 100;

  private final WalletService wallets;
  private final HistoryRepository history;

  HistoryService(WalletService wallets, HistoryRepository history) {
    this.wallets = wallets;
    this.history = history;
  }

  /**
   * One page of the caller's wallet history, newest first. 404 (before anything else) if the wallet
   * isn't the caller's. {@code from} is inclusive, {@code to} exclusive.
   */
  @Transactional(readOnly = true)
  public TransactionPage page(
      UUID walletId,
      UUID callerId,
      @Nullable String cursor,
      int limit,
      @Nullable TransactionType type,
      @Nullable Instant from,
      @Nullable Instant to) {
    Wallet wallet = wallets.get(walletId, callerId);
    if (from != null && to != null && !from.isBefore(to)) {
      throw new ApiException(ErrorCode.VALIDATION_FAILED, "'from' must be before 'to'");
    }
    Cursor after = cursor == null || cursor.isEmpty() ? null : Cursor.decode(cursor);

    // One extra row tells whether another page follows, without a separate count.
    List<HistoryRepository.Row> rows =
        history.find(wallet.ledgerAccountId(), type, from, to, after, limit + 1);
    boolean more = rows.size() > limit;
    List<HistoryRepository.Row> page = more ? rows.subList(0, limit) : rows;

    String next = null;
    if (more) {
      HistoryRepository.Row last = page.getLast();
      next = new Cursor(last.item().createdAt(), last.entryId()).encode();
    }
    return new TransactionPage(page.stream().map(HistoryRepository.Row::item).toList(), next);
  }
}
