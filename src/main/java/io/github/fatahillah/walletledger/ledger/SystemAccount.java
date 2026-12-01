package io.github.fatahillah.walletledger.ledger;

/** System accounts created by the Flyway migrations. */
public enum SystemAccount {
  /** Source of every top-up; allowed to go negative. */
  TOPUP_CLEARING("SYS_TOPUP_CLEARING");

  private final String code;

  SystemAccount(String code) {
    this.code = code;
  }

  public String code() {
    return code;
  }
}
