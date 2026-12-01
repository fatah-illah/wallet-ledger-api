package io.github.fatahillah.walletledger.transfer;

import io.github.fatahillah.walletledger.idempotency.IdempotencyKey;
import io.github.fatahillah.walletledger.idempotency.IdempotencyService;
import jakarta.validation.Valid;
import java.net.URI;
import java.util.Objects;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/transfers")
class TransferController {

  private final TransferService transfers;
  private final IdempotencyService idempotency;

  TransferController(TransferService transfers, IdempotencyService idempotency) {
    this.transfers = transfers;
    this.idempotency = idempotency;
  }

  /** Requires an Idempotency-Key header; a retry with the same key and body replays the result. */
  @PostMapping
  ResponseEntity<TransferResponse> create(
      @AuthenticationPrincipal Jwt jwt,
      @RequestHeader(name = IdempotencyKey.HEADER, required = false) @Nullable String key,
      @Valid @RequestBody TransferRequest request) {
    UUID callerId = callerId(jwt);
    var result =
        idempotency.execute(
            callerId,
            IdempotencyKey.require(key),
            "POST /api/v1/transfers",
            request,
            HttpStatus.CREATED,
            TransferResponse.class,
            () ->
                transfers.transfer(
                    callerId,
                    Objects.requireNonNull(request.fromWalletId(), "validated as @NotNull"),
                    Objects.requireNonNull(request.toWalletNumber(), "validated as @NotNull"),
                    Objects.requireNonNull(request.amount(), "validated as @NotNull"),
                    request.note()));
    return result.toResponse(
        HttpStatus.CREATED, URI.create("/api/v1/transfers/" + result.body().id()));
  }

  @GetMapping("/{id}")
  TransferResponse get(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id) {
    return transfers.get(id, callerId(jwt));
  }

  private static UUID callerId(Jwt jwt) {
    return UUID.fromString(jwt.getSubject());
  }
}
