package io.github.fatahillah.walletledger.history;

import io.github.fatahillah.walletledger.common.openapi.OpenApiConfig;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.time.Instant;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Tag(name = OpenApiConfig.TAG_HISTORY)
class HistoryController {

  private final HistoryService history;

  HistoryController(HistoryService history) {
    this.history = history;
  }

  @GetMapping("/api/v1/wallets/{id}/transactions")
  @Operation(
      operationId = "listTransactions",
      summary = "Transaction history of one of your wallets",
      description =
          "Newest first, cursor-paginated: pass `nextCursor` back as `cursor` (with the same"
              + " filters) for the next, older page; it is null on the last page. Amounts are"
              + " signed: + money in, - money out.")
  TransactionPage transactions(
      @AuthenticationPrincipal Jwt jwt,
      @PathVariable UUID id,
      @Parameter(description = "`nextCursor` from the previous page; omit for the first page")
          @RequestParam(required = false)
          @Nullable String cursor,
      @Parameter(description = "Items per page, 1-100")
          @RequestParam(defaultValue = "" + HistoryService.DEFAULT_LIMIT)
          @Min(1)
          @Max(HistoryService.MAX_LIMIT)
          int limit,
      @Parameter(description = "Only this kind of transaction") @RequestParam(required = false)
          @Nullable TransactionType type,
      @Parameter(
              description =
                  "Inclusive lower bound, ISO-8601 (e.g. 2026-12-01T00:00:00Z; URL-encode a"
                      + " + offset)",
              example = "2026-12-01T00:00:00Z")
          @RequestParam(required = false)
          @Nullable Instant from,
      @Parameter(description = "Exclusive upper bound, ISO-8601", example = "2026-12-02T00:00:00Z")
          @RequestParam(required = false)
          @Nullable Instant to) {
    return history.page(id, UUID.fromString(jwt.getSubject()), cursor, limit, type, from, to);
  }
}
