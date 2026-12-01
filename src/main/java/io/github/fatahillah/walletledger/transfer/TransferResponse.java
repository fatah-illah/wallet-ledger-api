package io.github.fatahillah.walletledger.transfer;

import java.time.Instant;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * One transfer from the caller's side. {@code walletId} is the caller's own wallet in it (the
 * source for OUTGOING, the destination for INCOMING); the other side appears only as a wallet
 * number, never as an id, owner or balance.
 */
public record TransferResponse(
    UUID id,
    Direction direction,
    UUID walletId,
    String fromWalletNumber,
    String toWalletNumber,
    long amount,
    @Nullable String note,
    Instant createdAt) {}
