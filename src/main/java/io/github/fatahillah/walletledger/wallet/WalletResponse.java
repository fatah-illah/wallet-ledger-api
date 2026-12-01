package io.github.fatahillah.walletledger.wallet;

import java.time.Instant;
import java.util.UUID;

/**
 * A wallet as its owner sees it. {@code balance} is in whole rupiah. The internal ledger account id
 * is never exposed.
 */
public record WalletResponse(
    UUID id,
    String walletNumber,
    String currency,
    WalletStatus status,
    long balance,
    Instant createdAt) {

  static WalletResponse from(Wallet wallet, long balance) {
    return new WalletResponse(
        wallet.id(),
        wallet.walletNumber(),
        wallet.currency(),
        wallet.status(),
        balance,
        wallet.createdAt());
  }
}
