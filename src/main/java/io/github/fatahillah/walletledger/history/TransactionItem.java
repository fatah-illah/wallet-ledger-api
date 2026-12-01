package io.github.fatahillah.walletledger.history;

import java.time.Instant;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * One line of a wallet's history.
 *
 * @param id the top-up or transfer id (the ledger journal id)
 * @param amount signed change to this wallet's balance in whole rupiah: + in, − out
 * @param counterpartyWalletNumber the other wallet of a transfer (never its id or owner)
 * @param note the transfer note, if any
 * @param createdAt when the posting transaction started
 */
public record TransactionItem(
    UUID id,
    TransactionType type,
    long amount,
    @Nullable String counterpartyWalletNumber,
    @Nullable String note,
    Instant createdAt) {}
