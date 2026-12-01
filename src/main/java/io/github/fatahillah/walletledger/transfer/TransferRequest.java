package io.github.fatahillah.walletledger.transfer;

import io.github.fatahillah.walletledger.wallet.WalletNumberFormat;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * {@code fromWalletId} must be one of the caller's wallets; the destination is addressed by its
 * public number. {@code amount} is whole rupiah. {@code note} is optional, shown to both sides.
 */
public record TransferRequest(
    @NotNull @Nullable UUID fromWalletId,
    @NotNull @WalletNumberFormat @Nullable String toWalletNumber,
    @NotNull @Positive @Nullable Long amount,
    @Size(max = 140)
        @Pattern(regexp = "[^\\p{Cntrl}]*", message = "must not contain control characters")
        @Nullable String note) {}
