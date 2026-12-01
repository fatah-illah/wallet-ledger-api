package io.github.fatahillah.walletledger.wallet;

import io.github.fatahillah.walletledger.common.openapi.OpenApiConfig;
import io.github.fatahillah.walletledger.ledger.LedgerAccountService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.Objects;
import java.util.UUID;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Admin powers over any user's wallet. Security restricts /api/v1/admin/** to ROLE_ADMIN; these are
 * the only endpoints that look a wallet up without its owner.
 */
@RestController
@RequestMapping("/api/v1/admin/wallets/{id}")
@Tag(name = OpenApiConfig.TAG_ADMIN)
class AdminWalletController {

  private final WalletService wallets;
  private final LedgerAccountService ledgerAccounts;

  AdminWalletController(WalletService wallets, LedgerAccountService ledgerAccounts) {
    this.wallets = wallets;
    this.ledgerAccounts = ledgerAccounts;
  }

  @PostMapping("/freeze")
  @Operation(
      operationId = "freezeWallet",
      summary = "Freeze any wallet",
      description =
          "A frozen wallet can't send, receive or be topped up; it keeps its balance. Idempotent"
              + " (`changed: false` if already frozen). Audited with the reason.")
  AdminWalletResponse freeze(
      @AuthenticationPrincipal Jwt jwt,
      @PathVariable UUID id,
      @Valid @RequestBody WalletStatusRequest request) {
    return change(jwt, id, WalletStatus.FROZEN, request);
  }

  @PostMapping("/unfreeze")
  @Operation(
      operationId = "unfreezeWallet",
      summary = "Unfreeze any wallet",
      description = "Idempotent (`changed: false` if already active). Audited with the reason.")
  AdminWalletResponse unfreeze(
      @AuthenticationPrincipal Jwt jwt,
      @PathVariable UUID id,
      @Valid @RequestBody WalletStatusRequest request) {
    return change(jwt, id, WalletStatus.ACTIVE, request);
  }

  private AdminWalletResponse change(
      Jwt jwt, UUID walletId, WalletStatus status, WalletStatusRequest request) {
    String reason = Objects.requireNonNull(request.reason(), "validated as @NotBlank");
    var result = wallets.changeStatus(walletId, status, UUID.fromString(jwt.getSubject()), reason);
    Wallet wallet = result.wallet();
    return new AdminWalletResponse(
        wallet.id(),
        wallet.ownerId(),
        wallet.walletNumber(),
        wallet.status(),
        ledgerAccounts.get(wallet.ledgerAccountId()).balance(),
        result.changed());
  }
}
