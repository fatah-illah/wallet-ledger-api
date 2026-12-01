package io.github.fatahillah.walletledger.wallet;

import jakarta.validation.Valid;
import java.util.Objects;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Idempotency-Key handling is added in Step 13. */
@RestController
class TopUpController {

  private final TopUpService topUps;

  TopUpController(TopUpService topUps) {
    this.topUps = topUps;
  }

  @PostMapping("/api/v1/wallets/{id}/top-ups")
  @ResponseStatus(HttpStatus.CREATED)
  TopUpResponse topUp(
      @AuthenticationPrincipal Jwt jwt,
      @PathVariable UUID id,
      @Valid @RequestBody TopUpRequest request) {
    long amount = Objects.requireNonNull(request.amount(), "validated as @NotNull");
    return topUps.topUp(id, UUID.fromString(jwt.getSubject()), amount);
  }
}
