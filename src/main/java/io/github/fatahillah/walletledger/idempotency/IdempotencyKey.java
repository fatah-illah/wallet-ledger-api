package io.github.fatahillah.walletledger.idempotency;

import io.github.fatahillah.walletledger.common.error.ApiException;
import io.github.fatahillah.walletledger.common.error.ErrorCode;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** The {@code Idempotency-Key} request header: required on money endpoints. */
public final class IdempotencyKey {

  public static final String HEADER = "Idempotency-Key";

  /** For the OpenAPI document. */
  public static final String DESCRIPTION =
      "Required. A unique value per logical operation (a UUID is recommended; 1-255 characters"
          + " from A-Z a-z 0-9 . _ : -). Reuse it only to retry the same request. Scoped to you;"
          + " remembered for 24 hours.";

  /** A UUID is recommended; any 1-255 characters from this set are accepted. */
  private static final Pattern FORMAT = Pattern.compile("[A-Za-z0-9._:-]{1,255}");

  private IdempotencyKey() {}

  /**
   * @throws ApiException 400 {@link ErrorCode#IDEMPOTENCY_KEY_INVALID} if missing or malformed
   */
  public static String require(@Nullable String header) {
    if (header == null || !FORMAT.matcher(header).matches()) {
      throw new ApiException(
          ErrorCode.IDEMPOTENCY_KEY_INVALID,
          "Header "
              + HEADER
              + " is required: 1-255 characters from A-Z a-z 0-9 . _ : - (a UUID is recommended)");
    }
    return header;
  }
}
