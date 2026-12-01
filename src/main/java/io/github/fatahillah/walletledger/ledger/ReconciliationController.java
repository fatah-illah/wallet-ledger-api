package io.github.fatahillah.walletledger.ledger;

import io.github.fatahillah.walletledger.common.openapi.OpenApiConfig;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Admin-only (SecurityConfig restricts /api/v1/admin/** to ROLE_ADMIN). Always 200: a failed check
 * is a result to report, not a request error; {@code balanced} says which.
 */
@RestController
@Tag(name = OpenApiConfig.TAG_ADMIN)
class ReconciliationController {

  private final ReconciliationService reconciliation;

  ReconciliationController(ReconciliationService reconciliation) {
    this.reconciliation = reconciliation;
  }

  @GetMapping("/api/v1/admin/reconciliation")
  @Operation(
      operationId = "reconcileLedger",
      summary = "Check the ledger against itself",
      description =
          "Recomputes every balance from its entries and checks that all balances and every"
              + " journal sum to 0. Always 200; `balanced` is false (and an ERROR is logged) if"
              + " anything is off.")
  ReconciliationResponse reconcile() {
    return ReconciliationResponse.from(reconciliation.run());
  }
}
