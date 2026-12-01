package io.github.fatahillah.walletledger.transfer;

/** A transfer as seen by the caller. */
public enum Direction {
  /** The caller sent it (also used when the caller owns both wallets). */
  OUTGOING,
  /** The caller received it. */
  INCOMING
}
