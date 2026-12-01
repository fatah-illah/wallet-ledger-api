package io.github.fatahillah.walletledger.ledger;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Admin-only (SecurityConfig restricts /api/v1/admin/** to ROLE_ADMIN). Always 200: a failed check
 * is a result to report, not a request error; {@code balanced} says which.
 */
@RestController
class ReconciliationController {

  private final ReconciliationService reconciliation;

  ReconciliationController(ReconciliationService reconciliation) {
    this.reconciliation = reconciliation;
  }

  @GetMapping("/api/v1/admin/reconciliation")
  ReconciliationResponse reconcile() {
    return ReconciliationResponse.from(reconciliation.run());
  }
}
