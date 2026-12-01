package io.github.fatahillah.walletledger.wallet;

import io.github.fatahillah.walletledger.common.openapi.OpenApiConfig;
import io.github.fatahillah.walletledger.idempotency.IdempotencyKey;
import io.github.fatahillah.walletledger.idempotency.IdempotencyService;
import io.github.fatahillah.walletledger.idempotency.IdempotentResult;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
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
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Tag(name = OpenApiConfig.TAG_TOP_UPS)
class TopUpController {

  private final TopUpService topUps;
  private final IdempotencyService idempotency;

  TopUpController(TopUpService topUps, IdempotencyService idempotency) {
    this.topUps = topUps;
    this.idempotency = idempotency;
  }

  /** Requires an Idempotency-Key header; a retry with the same key and body replays the result. */
  @PostMapping("/api/v1/wallets/{id}/top-ups")
  @ResponseStatus(HttpStatus.CREATED) // documents the status; ResponseEntity sets it at runtime
  @Operation(
      operationId = "topUpWallet",
      summary = "Top up one of your wallets",
      description =
          "Moves money from the system clearing account into your wallet (no payment gateway)."
              + " At most 50,000,000 IDR per top-up. Retrying with the same Idempotency-Key and"
              + " body returns the original result instead of topping up twice.")
  @ApiResponse(
      responseCode = "201",
      description = "Topped up (or the replay of an earlier identical request)",
      headers =
          @Header(
              name = IdempotentResult.REPLAYED_HEADER,
              description = "`true` when this response is a replay",
              schema = @Schema(type = "string", example = "true")))
  @ApiResponse(
      responseCode = "409",
      description = "IDEMPOTENCY_KEY_IN_USE: a request with this key is still running",
      content =
          @Content(
              mediaType = OpenApiConfig.PROBLEM_JSON,
              schema = @Schema(ref = OpenApiConfig.PROBLEM_REF)))
  @ApiResponse(
      responseCode = "422",
      description =
          "AMOUNT_LIMIT_EXCEEDED, WALLET_FROZEN, or IDEMPOTENCY_KEY_REUSED (same key, different"
              + " request)",
      content =
          @Content(
              mediaType = OpenApiConfig.PROBLEM_JSON,
              schema = @Schema(ref = OpenApiConfig.PROBLEM_REF)))
  ResponseEntity<TopUpResponse> topUp(
      @AuthenticationPrincipal Jwt jwt,
      @PathVariable UUID id,
      @Parameter(
              name = IdempotencyKey.HEADER,
              in = ParameterIn.HEADER,
              required = true,
              description = IdempotencyKey.DESCRIPTION,
              example = "3f2b8c1e-5d4a-4c7b-9e2f-1a6d8b0c4e7f")
          @RequestHeader(name = IdempotencyKey.HEADER, required = false)
          @Nullable String key,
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
