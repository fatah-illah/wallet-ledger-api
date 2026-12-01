package io.github.fatahillah.walletledger.transfer;

import jakarta.validation.Valid;
import java.net.URI;
import java.util.Objects;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Idempotency-Key handling is added in Step 13. */
@RestController
@RequestMapping("/api/v1/transfers")
class TransferController {

  private final TransferService transfers;

  TransferController(TransferService transfers) {
    this.transfers = transfers;
  }

  @PostMapping
  ResponseEntity<TransferResponse> create(
      @AuthenticationPrincipal Jwt jwt, @Valid @RequestBody TransferRequest request) {
    TransferResponse transfer =
        transfers.transfer(
            callerId(jwt),
            Objects.requireNonNull(request.fromWalletId(), "validated as @NotNull"),
            Objects.requireNonNull(request.toWalletNumber(), "validated as @NotNull"),
            Objects.requireNonNull(request.amount(), "validated as @NotNull"),
            request.note());
    return ResponseEntity.created(URI.create("/api/v1/transfers/" + transfer.id())).body(transfer);
  }

  @GetMapping("/{id}")
  TransferResponse get(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id) {
    return transfers.get(id, callerId(jwt));
  }

  private static UUID callerId(Jwt jwt) {
    return UUID.fromString(jwt.getSubject());
  }
}
