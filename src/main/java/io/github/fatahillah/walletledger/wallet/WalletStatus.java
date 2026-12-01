package io.github.fatahillah.walletledger.wallet;

public enum WalletStatus {
  ACTIVE,
  /** Can neither send nor receive (set by an admin, Step 12). */
  FROZEN
}
