package io.github.fatahillah.walletledger.wallet;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import org.jspecify.annotations.Nullable;

/**
 * {@code amount} in whole rupiah, as a JSON integer. Decimals and strings are rejected by the JSON
 * reader (see spring.jackson in application.yml); the upper limit is checked by the service because
 * it is configurable.
 */
public record TopUpRequest(
    @Schema(
            description = "Whole rupiah, a JSON integer (no decimals), 1 to 50,000,000",
            example = "150000",
            requiredMode = Schema.RequiredMode.REQUIRED)
        @NotNull
        @Positive
        @Nullable Long amount) {}
