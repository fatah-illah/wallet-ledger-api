package io.github.fatahillah.walletledger.wallet;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import org.jspecify.annotations.Nullable;

/**
 * {@code amount} in whole rupiah, as a JSON integer. Decimals and strings are rejected by the JSON
 * reader (see spring.jackson in application.yml); the upper limit is checked by the service because
 * it is configurable.
 */
public record TopUpRequest(@NotNull @Positive @Nullable Long amount) {}
