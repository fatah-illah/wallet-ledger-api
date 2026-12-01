package io.github.fatahillah.walletledger.ledger;

public enum JournalType {
  TOPUP,
  TRANSFER,
  /** Cancels an earlier journal with the opposite entries. Created only by reverse(). */
  REVERSAL
}
