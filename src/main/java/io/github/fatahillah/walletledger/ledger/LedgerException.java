package io.github.fatahillah.walletledger.ledger;

/**
 * A caller asked the ledger to do something that breaks its rules (an unbalanced journal, an
 * unknown account, a second reversal). That is a bug in the calling code, not a client error, so it
 * is deliberately left to the catch-all handler (500) rather than mapped to a 4xx.
 */
public class LedgerException extends RuntimeException {

  public LedgerException(String message) {
    super(message);
  }
}
