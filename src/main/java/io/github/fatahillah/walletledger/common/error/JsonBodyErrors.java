package io.github.fatahillah.walletledger.common.error;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.temporal.Temporal;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.springframework.http.converter.HttpMessageNotReadableException;
import tools.jackson.core.JacksonException;
import tools.jackson.core.exc.InputCoercionException;
import tools.jackson.databind.exc.MismatchedInputException;
import tools.jackson.databind.exc.PropertyBindingException;

/**
 * Wording for an unreadable request body. Truly invalid JSON (or no body) gets one generic message.
 * Valid JSON with a field of the wrong type or format names the field and what it must be, e.g.
 * "Field 'amount' must be a whole number". The rejected value is never echoed back.
 */
final class JsonBodyErrors {

  static final String INVALID_JSON = "Request body is missing or not valid JSON";

  /** Field paths come from our DTOs, but stay defensive: anything else gets the generic text. */
  private static final Pattern SAFE_PATH = Pattern.compile("[A-Za-z0-9_.\\[\\]]{1,100}");

  private JsonBodyErrors() {}

  static String detail(HttpMessageNotReadableException ex) {
    for (Throwable t = ex.getCause(); t != null; t = t.getCause()) {
      if (t instanceof PropertyBindingException unknown) {
        return field(unknown).map(f -> "Unknown field '" + f + "'").orElse(INVALID_JSON);
      }
      if (t instanceof MismatchedInputException mismatch) {
        return wrongType(mismatch, expectation(mismatch.getTargetType()));
      }
      if (t instanceof InputCoercionException outOfRange) {
        return wrongType(outOfRange, "is out of range");
      }
    }
    return INVALID_JSON;
  }

  private static String wrongType(JacksonException ex, String expectation) {
    if (ex.getPath().isEmpty()) {
      return "Request body must be a JSON object";
    }
    return field(ex)
        .map(f -> "Field '" + f + "' " + expectation)
        .orElse("Request body has a field with the wrong type or format");
  }

  /** e.g. {@code amount}, {@code items[2].amount}; empty if the path is not a plain identifier. */
  private static Optional<String> field(JacksonException ex) {
    List<JacksonException.Reference> path = ex.getPath();
    var out = new StringBuilder();
    for (JacksonException.Reference ref : path) {
      if (ref.getPropertyName() != null) {
        out.append(out.isEmpty() ? "" : ".").append(ref.getPropertyName());
      } else if (ref.getIndex() >= 0) {
        out.append('[').append(ref.getIndex()).append(']');
      }
    }
    String name = out.toString();
    return SAFE_PATH.matcher(name).matches() ? Optional.of(name) : Optional.empty();
  }

  private static String expectation(@Nullable Class<?> type) {
    if (type == null) {
      return "has the wrong type or format";
    }
    if (type == long.class
        || type == Long.class
        || type == int.class
        || type == Integer.class
        || type == short.class
        || type == Short.class
        || type == BigInteger.class) {
      return "must be a whole number";
    }
    if (type == double.class
        || type == Double.class
        || type == float.class
        || type == Float.class
        || type == BigDecimal.class) {
      return "must be a number";
    }
    if (type == boolean.class || type == Boolean.class) {
      return "must be true or false";
    }
    if (CharSequence.class.isAssignableFrom(type)) {
      return "must be a string";
    }
    if (type == UUID.class) {
      return "must be a UUID";
    }
    if (type.isEnum()) {
      return "must be one of: "
          + Arrays.stream(type.getEnumConstants())
              .map(String::valueOf)
              .collect(Collectors.joining(", "));
    }
    if (Temporal.class.isAssignableFrom(type)) {
      return "must be an ISO-8601 date-time";
    }
    if (type.isArray() || Collection.class.isAssignableFrom(type)) {
      return "must be an array";
    }
    return "has the wrong type or format";
  }
}
