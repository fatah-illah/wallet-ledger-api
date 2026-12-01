package io.github.fatahillah.walletledger.ledger;

import java.time.Instant;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * A ledger account as stored. {@code balance} is in whole rupiah and always equals the sum of the
 * account's entries (maintained by the database, checked by reconciliation).
 */
public record LedgerAccount(
    UUID id,
    AccountType type,
    @Nullable String code,
    String currency,
    long balance,
    boolean allowNegative,
    Instant createdAt) {}
