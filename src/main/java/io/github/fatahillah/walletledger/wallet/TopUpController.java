package io.github.fatahillah.walletledger.wallet;

import io.github.fatahillah.walletledger.idempotency.IdempotencyKey;
import io.github.fatahillah.walletledger.idempotency.IdempotencyService;
import jakarta.validation.Valid;
import java.util.Objects;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

@RestController
class TopUpController {

  private final TopUpService topUps;
  private final IdempotencyService idempotency;

  TopUpController(TopUpService topUps, IdempotencyService idempotency) {
    this.topUps = topUps;
    this.idempotency = idempotency;
  }

  /** Requires an Idempotency-Key header; a retry with the same key and body replays the result. */
  @PostMapping("/api/v1/wallets/{id}/top-ups")
  ResponseEntity<TopUpResponse> topUp(
      @AuthenticationPrincipal Jwt jwt,
      @PathVariable UUID id,
      @RequestHeader(name = IdempotencyKey.HEADER, required = false) @Nullable String key,
      @Valid @RequestBody TopUpRequest request) {
    UUID userId = UUID.fromString(jwt.getSubject());
    long amount = Objects.requireNonNull(request.amount(), "validated as @NotNull");
    return idempotency
        .execute(
            userId,
            IdempotencyKey.require(key),
            "POST /api/v1/wallets/" + id + "/top-ups",
            request,
            HttpStatus.CREATED,
            TopUpResponse.class,
            () -> topUps.topUp(id, userId, amount))
        .toResponse(HttpStatus.CREATED, null);
  }
}
