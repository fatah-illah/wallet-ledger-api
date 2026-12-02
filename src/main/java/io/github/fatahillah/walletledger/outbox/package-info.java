/**
 * Transactional outbox: the wallet events (TopUpCompleted, TransferCompleted), written in the same
 * database transaction as the posting they describe.
 */
@NullMarked
package io.github.fatahillah.walletledger.outbox;

import org.jspecify.annotations.NullMarked;
