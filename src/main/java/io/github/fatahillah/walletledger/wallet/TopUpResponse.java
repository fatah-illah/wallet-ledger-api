package io.github.fatahillah.walletledger.wallet;

import java.time.Instant;
import java.util.UUID;

/**
 * A completed top-up. {@code id} is the ledger journal id; {@code balance} is the wallet's balance
 * right after this top-up (whole rupiah).
 */
public record TopUpResponse(UUID id, UUID walletId, long amount, long balance, Instant createdAt) {}
