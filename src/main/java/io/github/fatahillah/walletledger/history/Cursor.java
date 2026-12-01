package io.github.fatahillah.walletledger.history;

import io.github.fatahillah.walletledger.common.error.ApiException;
import io.github.fatahillah.walletledger.common.error.ErrorCode;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.UUID;

/**
 * Position after the last item of a page: its (created_at, entry id), the history's sort key.
 * Encoded as opaque base64url text so clients don't depend on its contents. It only says where to
 * continue; which wallet and filters apply always come from the request itself, so a forged or
 * foreign cursor can't reveal anything.
 */
record Cursor(Instant createdAt, UUID entryId) {

  private static final String VERSION = "v1";

  String encode() {
    long micros = ChronoUnit.MICROS.between(Instant.EPOCH, createdAt);
    String raw = VERSION + ":" + micros + ":" + entryId;
    return Base64.getUrlEncoder()
        .withoutPadding()
        .encodeToString(raw.getBytes(StandardCharsets.UTF_8));
  }

  static Cursor decode(String encoded) {
    try {
      String raw = new String(Base64.getUrlDecoder().decode(encoded), StandardCharsets.UTF_8);
      String[] parts = raw.split(":", -1);
      if (parts.length != 3 || !parts[0].equals(VERSION)) {
        throw invalid();
      }
      Instant createdAt = Instant.EPOCH.plus(Long.parseLong(parts[1]), ChronoUnit.MICROS);
      return new Cursor(createdAt, UUID.fromString(parts[2]));
    } catch (IllegalArgumentException | ArithmeticException e) {
      // Covers bad base64, a non-numeric time and a malformed UUID.
      throw invalid();
    }
  }

  private static ApiException invalid() {
    return new ApiException(ErrorCode.MALFORMED_REQUEST, "Invalid cursor");
  }
}
