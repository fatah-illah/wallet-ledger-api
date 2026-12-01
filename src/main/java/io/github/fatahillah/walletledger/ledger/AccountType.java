package io.github.fatahillah.walletledger.ledger;

public enum AccountType {
  /** Backs exactly one wallet; never negative. */
  WALLET,
  /** Internal account found by its code, e.g. {@link SystemAccount#TOPUP_CLEARING}. */
  SYSTEM
}
