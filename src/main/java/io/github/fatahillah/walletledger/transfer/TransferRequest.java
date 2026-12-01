package io.github.fatahillah.walletledger.transfer;

import io.github.fatahillah.walletledger.wallet.WalletNumberFormat;
import io.swagger.v3.oas.annotations.media.Schema;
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
    @Schema(
            description = "One of your wallets",
            example = "01a2316e-0f3c-7a2b-9c4d-5e6f7a8b9c0d",
            requiredMode = Schema.RequiredMode.REQUIRED)
        @NotNull
        @Nullable UUID fromWalletId,
    @Schema(
            description = "The recipient's 10-digit wallet number (last digit is a Luhn check)",
            example = "1234567897",
            requiredMode = Schema.RequiredMode.REQUIRED)
        @NotNull
        @WalletNumberFormat
        @Nullable String toWalletNumber,
    @Schema(
            description = "Whole rupiah, a JSON integer (no decimals), 1 to 50,000,000",
            example = "25000",
            requiredMode = Schema.RequiredMode.REQUIRED)
        @NotNull
        @Positive
        @Nullable Long amount,
    @Schema(description = "Optional, shown to both sides; up to 140 characters", example = "Lunch")
        @Size(max = 140)
        @Pattern(regexp = "[^\\p{Cntrl}]*", message = "must not contain control characters")
        @Nullable String note) {}
