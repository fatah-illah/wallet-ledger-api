/**
 * Double-entry ledger: accounts, append-only journals and their entries, the posting service and
 * reconciliation. No HTTP endpoints; wallets, top-ups and transfers post through {@link
 * io.github.fatahillah.walletledger.ledger.PostingService}.
 */
@NullMarked
package io.github.fatahillah.walletledger.ledger;

import org.jspecify.annotations.NullMarked;
