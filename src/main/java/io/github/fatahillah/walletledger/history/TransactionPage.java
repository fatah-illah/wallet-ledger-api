package io.github.fatahillah.walletledger.history;

import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * One page, newest first. Pass {@code nextCursor} back as {@code cursor} (with the same filters)
 * for the next, older page; it is null on the last page.
 */
public record TransactionPage(List<TransactionItem> items, @Nullable String nextCursor) {

  public TransactionPage {
    items = List.copyOf(items);
  }
}
