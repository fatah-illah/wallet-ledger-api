package io.github.fatahillah.walletledger.wallet;

import java.util.UUID;

/**
 * A wallet as an admin sees it after a status change. {@code changed} is false when the wallet
 * already had the requested status (the call is idempotent).
 */
public record AdminWalletResponse(
    UUID id,
    UUID ownerId,
    String walletNumber,
    WalletStatus status,
    long balance,
    boolean changed) {}
