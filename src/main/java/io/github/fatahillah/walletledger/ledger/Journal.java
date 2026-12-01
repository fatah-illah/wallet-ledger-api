package io.github.fatahillah.walletledger.ledger;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** A posted (and therefore immutable) journal with its entries. */
public record Journal(
    UUID id,
    JournalType type,
    @Nullable UUID reversesId,
    String description,
    Instant createdAt,
    List<Entry> entries) {

  public Journal {
    entries = List.copyOf(entries);
  }

  /** {@code amount} is the signed change to the account's balance. */
  public record Entry(UUID id, UUID accountId, long amount) {}
}
