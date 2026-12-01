package io.github.fatahillah.walletledger.wallet;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.jspecify.annotations.Nullable;

/** Why an admin is freezing or unfreezing a wallet; stored in the audit trail. */
public record WalletStatusRequest(
    @NotBlank
        @Size(max = 200)
        @Pattern(regexp = "[^\\p{Cntrl}]*", message = "must not contain control characters")
        @Nullable String reason) {}
