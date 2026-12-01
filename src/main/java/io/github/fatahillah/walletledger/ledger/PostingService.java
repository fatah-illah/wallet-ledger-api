package io.github.fatahillah.walletledger.ledger;

import io.github.fatahillah.walletledger.common.error.ApiException;
import io.github.fatahillah.walletledger.common.error.ErrorCode;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The only way money moves. A journal and all its entries are written in one database transaction;
 * callers (top-up, transfer) run their own writes in the same transaction.
 */
@Service
public class PostingService {

  private final LedgerRepository ledger;

  PostingService(LedgerRepository ledger) {
    this.ledger = ledger;
  }

  /**
   * Posts a balanced journal.
   *
   * @throws ApiException {@link ErrorCode#INSUFFICIENT_FUNDS} if a non-negative account would go
   *     below 0; nothing is written
   * @throws LedgerException if the postings break the ledger rules (a bug in the caller)
   */
  @Transactional
  public Journal post(JournalType type, String description, List<Posting> postings) {
    if (type == JournalType.REVERSAL) {
      throw new LedgerException("Reversals are created with reverse(journalId)");
    }
    return write(type, null, description, postings);
  }

  /**
   * Cancels a journal by posting a new REVERSAL journal with every amount negated. The original
   * stays untouched (the ledger is append-only). A journal can be reversed once, and a reversal
   * itself cannot be reversed.
   *
   * @throws ApiException {@link ErrorCode#INSUFFICIENT_FUNDS} if the money has already been spent
   */
  @Transactional
  public Journal reverse(UUID journalId, String description) {
    Journal original =
        ledger
            .findJournal(journalId)
            .orElseThrow(() -> new LedgerException("Journal " + journalId + " does not exist"));
    if (original.type() == JournalType.REVERSAL) {
      throw new LedgerException("A reversal cannot be reversed; post a new journal instead");
    }
    if (ledger.isReversed(journalId)) {
      throw new LedgerException("Journal " + journalId + " has already been reversed");
    }
    List<Posting> opposite =
        original.entries().stream()
            .map(e -> new Posting(e.accountId(), Math.negateExact(e.amount())))
            .toList();
    // The UNIQUE (reverses_id) constraint stops a concurrent second reversal.
    return write(JournalType.REVERSAL, journalId, description, opposite);
  }

  private Journal write(
      JournalType type, @Nullable UUID reversesId, String description, List<Posting> postings) {
    JournalRules.validate(postings);
    JournalRules.validateDescription(description);

    List<Posting> ordered =
        postings.stream()
            .sorted(Comparator.comparing(Posting::accountId, JournalRules.LOCK_ORDER))
            .toList();

    // Lock every account in ascending id order. All money movements lock in the same order, so
    // two journals touching the same accounts wait for each other instead of deadlocking.
    for (Posting posting : ordered) {
      LedgerAccount account =
          ledger
              .lockAccount(posting.accountId())
              .orElseThrow(() ->
                  new LedgerException("Ledger account " + posting.accountId() + " does not exist"));
      if (!account.allowNegative() && Math.addExact(account.balance(), posting.amount()) < 0) {
        // Detail kept generic: it may reach a client, and must not reveal the other account.
        throw new ApiException(ErrorCode.INSUFFICIENT_FUNDS, "Insufficient funds");
      }
    }

    UUID journalId = ledger.insertJournal(type, reversesId, description);
    // Each insert updates the account's stored balance via a trigger (V3__ledger.sql).
    ordered.forEach(posting -> ledger.insertEntry(journalId, posting));
    return ledger
        .findJournal(journalId)
        .orElseThrow(() -> new IllegalStateException("Journal just written is missing"));
  }
}
