package io.github.fatahillah.walletledger.wallet;

import java.time.Instant;
import java.util.UUID;

/** A wallet as stored. Its money lives in the ledger account {@code ledgerAccountId}. */
public record Wallet(
    UUID id,
    UUID ownerId,
    int slot,
    String walletNumber,
    UUID ledgerAccountId,
    String currency,
    WalletStatus status,
    Instant createdAt) {}
