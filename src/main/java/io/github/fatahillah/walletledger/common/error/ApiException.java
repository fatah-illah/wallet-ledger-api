package io.github.fatahillah.walletledger.common.error;

/**
 * A business error with a stable {@link ErrorCode}. The message is safe to show to clients; never
 * put internal details (SQL, ids of other users' resources, stack traces) in it.
 */
public class ApiException extends RuntimeException {

  private final ErrorCode code;

  public ApiException(ErrorCode code, String detail) {
    super(detail);
    this.code = code;
  }

  public ErrorCode code() {
    return code;
  }

  /**
   * The single not-found error for anything the caller may not see, so a missing id and someone
   * else's id are indistinguishable.
   */
  public static ApiException notFound() {
    return new ApiException(ErrorCode.RESOURCE_NOT_FOUND, "Resource not found");
  }
}
