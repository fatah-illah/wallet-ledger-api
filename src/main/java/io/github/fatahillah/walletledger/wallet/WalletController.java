package io.github.fatahillah.walletledger.wallet;

import io.github.fatahillah.walletledger.ledger.LedgerAccountService;
import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Every endpoint works only on the caller's own wallets (the owner comes from the token). */
@RestController
@RequestMapping("/api/v1/wallets")
class WalletController {

  private final WalletService wallets;
  private final LedgerAccountService ledgerAccounts;

  WalletController(WalletService wallets, LedgerAccountService ledgerAccounts) {
    this.wallets = wallets;
    this.ledgerAccounts = ledgerAccounts;
  }

  @PostMapping
  ResponseEntity<WalletResponse> create(@AuthenticationPrincipal Jwt jwt) {
    Wallet wallet = wallets.create(ownerId(jwt));
    return ResponseEntity.created(URI.create("/api/v1/wallets/" + wallet.id()))
        .body(WalletResponse.from(wallet, 0));
  }

  @GetMapping
  WalletListResponse list(@AuthenticationPrincipal Jwt jwt) {
    List<Wallet> owned = wallets.list(ownerId(jwt));
    Map<UUID, Long> balances =
        ledgerAccounts.balances(owned.stream().map(Wallet::ledgerAccountId).toList());
    return new WalletListResponse(
        owned.stream()
            .map(w -> WalletResponse.from(w, balances.getOrDefault(w.ledgerAccountId(), 0L)))
            .toList());
  }

  @GetMapping("/{id}")
  WalletResponse get(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id) {
    Wallet wallet = wallets.get(id, ownerId(jwt));
    return WalletResponse.from(wallet, ledgerAccounts.get(wallet.ledgerAccountId()).balance());
  }

  private static UUID ownerId(Jwt jwt) {
    return UUID.fromString(jwt.getSubject());
  }
}
