package io.github.fatahillah.walletledger.transfer;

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
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/transfers")
@Tag(name = OpenApiConfig.TAG_TRANSFERS)
class TransferController {

  private final TransferService transfers;
  private final IdempotencyService idempotency;

  TransferController(TransferService transfers, IdempotencyService idempotency) {
    this.transfers = transfers;
    this.idempotency = idempotency;
  }

  /** Requires an Idempotency-Key header; a retry with the same key and body replays the result. */
  @PostMapping
  @ResponseStatus(HttpStatus.CREATED) // documents the status; ResponseEntity sets it at runtime
  @Operation(
      operationId = "createTransfer",
      summary = "Send money from one of your wallets",
      description =
          "The destination is any wallet's 10-digit number (with a check digit, so typos are"
              + " caught). At most 50,000,000 IDR per transfer. Retrying with the same"
              + " Idempotency-Key and body returns the original transfer instead of sending"
              + " twice.")
  @ApiResponse(
      responseCode = "201",
      description = "Sent (or the replay of an earlier identical request)",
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
          "INSUFFICIENT_FUNDS, RECIPIENT_NOT_FOUND, SAME_WALLET, AMOUNT_LIMIT_EXCEEDED,"
              + " WALLET_FROZEN, or IDEMPOTENCY_KEY_REUSED (same key, different request)",
      content =
          @Content(
              mediaType = OpenApiConfig.PROBLEM_JSON,
              schema = @Schema(ref = OpenApiConfig.PROBLEM_REF)))
  ResponseEntity<TransferResponse> create(
      @AuthenticationPrincipal Jwt jwt,
      @Parameter(
              name = IdempotencyKey.HEADER,
              in = ParameterIn.HEADER,
              required = true,
              description = IdempotencyKey.DESCRIPTION,
              example = "3f2b8c1e-5d4a-4c7b-9e2f-1a6d8b0c4e7f")
          @RequestHeader(name = IdempotencyKey.HEADER, required = false)
          @Nullable String key,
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
  @Operation(
      operationId = "getTransfer",
      summary = "A transfer you sent or received",
      description =
          "OUTGOING for the sender, INCOMING for the recipient. The other side appears only as a"
              + " wallet number.")
  TransferResponse get(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id) {
    return transfers.get(id, callerId(jwt));
  }

  private static UUID callerId(Jwt jwt) {
    return UUID.fromString(jwt.getSubject());
  }
}
