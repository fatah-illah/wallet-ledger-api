package io.github.fatahillah.walletledger.ledger;

import java.util.UUID;

/**
 * One line of a journal to be posted: the signed change to an account's balance, in whole rupiah.
 * Positive increases the balance, negative decreases it.
 */
public record Posting(UUID accountId, long amount) {}
