package io.github.fatahillah.walletledger.history;

/** What a history item is, from the wallet owner's side. */
public enum TransactionType {
  TOPUP,
  TRANSFER_IN,
  TRANSFER_OUT,
  /** A correcting journal (PostingService.reverse); no public endpoint creates these yet. */
  REVERSAL
}
