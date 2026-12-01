package io.github.fatahillah.walletledger.ledger;

import java.util.Collection;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class LedgerAccountService {

  private final LedgerRepository ledger;

  LedgerAccountService(LedgerRepository ledger) {
    this.ledger = ledger;
  }

  /** Opens a new non-negative account with balance 0, to back one wallet. */
  @Transactional
  public LedgerAccount openWalletAccount() {
    return get(ledger.insertAccount(AccountType.WALLET));
  }

  @Transactional(readOnly = true)
  public LedgerAccount get(UUID accountId) {
    return ledger
        .findAccount(accountId)
        .orElseThrow(() -> new LedgerException("Ledger account " + accountId + " does not exist"));
  }

  /** Current balances of the given accounts in one query; unknown ids are simply absent. */
  @Transactional(readOnly = true)
  public Map<UUID, Long> balances(Collection<UUID> accountIds) {
    return ledger.findBalances(accountIds);
  }

  @Transactional(readOnly = true)
  public LedgerAccount get(SystemAccount account) {
    return ledger
        .findAccountByCode(account.code())
        .orElseThrow(() -> new LedgerException("System account " + account.code() + " is missing"));
  }
}
