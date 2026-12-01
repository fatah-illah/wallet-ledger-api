package io.github.fatahillah.walletledger.common.error;

import io.github.fatahillah.walletledger.common.web.RequestIdFilter;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;
import org.springframework.web.servlet.resource.NoResourceFoundException;

/**
 * Turns every error into an RFC 9457 {@link ProblemDetail} with two extra properties: a stable
 * {@code code} ({@link ErrorCode}) and the {@code requestId} of the call.
 */
@RestControllerAdvice
public class GlobalExceptionHandler extends ResponseEntityExceptionHandler {

  private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

  @ExceptionHandler(ApiException.class)
  ResponseEntity<ProblemDetail> handleApi(ApiException ex) {
    return respond(problem(ex.code(), ex.getMessage()));
  }

  /**
   * Missing, expired, tampered or otherwise invalid credentials. Security routes these here (see
   * SecurityConfig) so 401s have the same shape as every other error. The detail is deliberately
   * the same for every cause, so it tells an attacker nothing about why the token was rejected.
   */
  @ExceptionHandler(AuthenticationException.class)
  ResponseEntity<ProblemDetail> handleAuthentication(AuthenticationException ex) {
    return ResponseEntity.status(ErrorCode.UNAUTHORIZED.status())
        .header(HttpHeaders.WWW_AUTHENTICATE, "Bearer")
        .body(problem(ErrorCode.UNAUTHORIZED, "A valid access token is required"));
  }

  @ExceptionHandler(AccessDeniedException.class)
  ResponseEntity<ProblemDetail> handleAccessDenied(AccessDeniedException ex) {
    return respond(problem(ErrorCode.FORBIDDEN, "You do not have permission for this action"));
  }

  @ExceptionHandler(MethodArgumentTypeMismatchException.class)
  ResponseEntity<ProblemDetail> handleTypeMismatch(MethodArgumentTypeMismatchException ex) {
    return respond(
        problem(ErrorCode.MALFORMED_REQUEST, "Invalid value for '" + ex.getName() + "'"));
  }

  /** Anything unexpected: log it in full, but never leak internals to the client. */
  @ExceptionHandler(Exception.class)
  ResponseEntity<ProblemDetail> handleUnexpected(Exception ex) {
    log.error("Unhandled exception", ex);
    return respond(problem(ErrorCode.INTERNAL_ERROR, "An unexpected error occurred"));
  }

  /**
   * Called by the base class for all Spring MVC exceptions it knows (400/404/405/415, ...). We map
   * them to our codes and our wording so every response has the same shape.
   */
  @Override
  protected ResponseEntity<Object> handleExceptionInternal(
      Exception ex,
      @Nullable Object body,
      HttpHeaders headers,
      HttpStatusCode statusCode,
      WebRequest request) {
    ProblemDetail pd =
        switch (ex) {
          case MethodArgumentNotValidException e -> validationProblem(e);
          case HandlerMethodValidationException e ->
              problem(ErrorCode.VALIDATION_FAILED, "Request parameters are invalid");
          case HttpMessageNotReadableException e ->
              problem(ErrorCode.MALFORMED_REQUEST, "Request body is missing or not valid JSON");
          case NoResourceFoundException e ->
              problem(ErrorCode.RESOURCE_NOT_FOUND, "Resource not found");
          case HttpRequestMethodNotSupportedException e ->
              problem(ErrorCode.METHOD_NOT_ALLOWED, e.getMessage());
          case HttpMediaTypeNotSupportedException e ->
              problem(ErrorCode.UNSUPPORTED_MEDIA_TYPE, e.getMessage());
          default -> genericProblem(statusCode);
        };
    return ResponseEntity.status(pd.getStatus()).headers(headers).body(pd);
  }

  private ProblemDetail validationProblem(MethodArgumentNotValidException ex) {
    ProblemDetail pd = problem(ErrorCode.VALIDATION_FAILED, "One or more fields are invalid");
    List<Map<String, String>> errors =
        ex.getBindingResult().getFieldErrors().stream()
            .sorted(Comparator.comparing(fe -> fe.getField()))
            .map(fe ->
                Map.of(
                    "field", fe.getField(),
                    "message", String.valueOf(fe.getDefaultMessage())))
            .toList();
    pd.setProperty("errors", errors);
    return pd;
  }

  private ProblemDetail genericProblem(HttpStatusCode status) {
    if (status.is5xxServerError()) {
      return problem(ErrorCode.INTERNAL_ERROR, "An unexpected error occurred");
    }
    return problem(ErrorCode.MALFORMED_REQUEST, "The request could not be processed");
  }

  static ProblemDetail problem(ErrorCode code, String detail) {
    ProblemDetail pd = ProblemDetail.forStatusAndDetail(code.status(), detail);
    pd.setTitle(code.title());
    pd.setProperty("code", code.name());
    String requestId = MDC.get(RequestIdFilter.MDC_KEY);
    if (requestId != null) {
      pd.setProperty("requestId", requestId);
    }
    return pd;
  }

  private static ResponseEntity<ProblemDetail> respond(ProblemDetail pd) {
    return ResponseEntity.status(pd.getStatus()).body(pd);
  }
}
