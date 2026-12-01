package io.github.fatahillah.walletledger.history;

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
class HistoryController {

  private final HistoryService history;

  HistoryController(HistoryService history) {
    this.history = history;
  }

  /**
   * {@code from}/{@code to} are ISO-8601 instants, e.g. {@code 2026-12-01T00:00:00Z} or with an
   * offset such as {@code +07:00}.
   */
  @GetMapping("/api/v1/wallets/{id}/transactions")
  TransactionPage transactions(
      @AuthenticationPrincipal Jwt jwt,
      @PathVariable UUID id,
      @RequestParam(required = false) @Nullable String cursor,
      @RequestParam(defaultValue = "" + HistoryService.DEFAULT_LIMIT)
          @Min(1)
          @Max(HistoryService.MAX_LIMIT)
          int limit,
      @RequestParam(required = false) @Nullable TransactionType type,
      @RequestParam(required = false) @Nullable Instant from,
      @RequestParam(required = false) @Nullable Instant to) {
    return history.page(id, UUID.fromString(jwt.getSubject()), cursor, limit, type, from, to);
  }
}
