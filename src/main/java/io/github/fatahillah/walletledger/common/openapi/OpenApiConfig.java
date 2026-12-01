package io.github.fatahillah.walletledger.common.openapi;

import io.github.fatahillah.walletledger.common.error.ErrorCode;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.media.ArraySchema;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.IntegerSchema;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.ObjectSchema;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.media.StringSchema;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.responses.ApiResponses;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import io.swagger.v3.oas.models.servers.Server;
import io.swagger.v3.oas.models.tags.Tag;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * The OpenAPI document served at /v3/api-docs and rendered by Swagger UI at /swagger-ui.html.
 *
 * <ul>
 *   <li>{@code bearerAuth}: HTTP bearer JWT, required on every operation unless it declares
 *       otherwise (register and login do). Swagger UI's "Authorize" button uses it.
 *   <li>{@code Problem}: the RFC 9457 error body of every error response, with this API's stable
 *       error code (all {@link ErrorCode} values) and {@code requestId}.
 *   <li>Standard error responses are added to every operation by rule, so they can't be forgotten
 *       on a new endpoint; endpoint-specific ones (409, 422) are declared on the endpoint.
 * </ul>
 */
@Configuration(proxyBeanMethods = false)
public class OpenApiConfig {

  public static final String BEARER = "bearerAuth";
  public static final String PROBLEM_REF = "#/components/schemas/Problem";
  public static final String PROBLEM_JSON = "application/problem+json";

  /** Tag names, in the order Swagger UI shows them. */
  public static final String TAG_AUTH = "Auth";

  public static final String TAG_USERS = "Users";
  public static final String TAG_WALLETS = "Wallets";
  public static final String TAG_TOP_UPS = "Top-ups";
  public static final String TAG_TRANSFERS = "Transfers";
  public static final String TAG_HISTORY = "History";
  public static final String TAG_ADMIN = "Admin";

  @Bean
  OpenAPI openApi() {
    return new OpenAPI()
        .info(
            new Info()
                .title("Wallet Ledger API")
                .version("v1")
                .description(
                    """
                    IDR wallets backed by a double-entry ledger. Amounts are whole rupiah \
                    (JSON integers). Call POST /api/v1/auth/register or /login, then use \
                    "Authorize" with the returned accessToken (valid 15 minutes). Money \
                    endpoints require an Idempotency-Key header. Errors are RFC 9457 \
                    problem details with a stable `code` and the call's `requestId`.\
                    """))
        .tags(
            List.of(
                new Tag().name(TAG_AUTH).description("Register and log in (no token needed)"),
                new Tag().name(TAG_USERS).description("The authenticated user"),
                new Tag().name(TAG_WALLETS).description("Your wallets (up to 5)"),
                new Tag().name(TAG_TOP_UPS).description("Add money to your wallet"),
                new Tag().name(TAG_TRANSFERS).description("Send money to any wallet number"),
                new Tag().name(TAG_HISTORY).description("Your wallet's transaction history"),
                new Tag().name(TAG_ADMIN).description("Admin only (role ADMIN)")))
        .components(
            new Components()
                .addSecuritySchemes(
                    BEARER,
                    new SecurityScheme()
                        .type(SecurityScheme.Type.HTTP)
                        .scheme("bearer")
                        .bearerFormat("JWT")
                        .description(
                            "accessToken from POST /api/v1/auth/login or /register (RS256, 15"
                                + " minutes)"))
                .addSchemas("Problem", problemSchema()))
        // Relative: "Try it out" calls the origin Swagger UI was loaded from, so it works behind
        // a proxy (e.g. Codespaces port forwarding) without trusting X-Forwarded-* headers.
        .servers(List.of(new Server().url("/").description("This server")))
        .addSecurityItem(new SecurityRequirement().addList(BEARER));
  }

  /** Adds the standard error responses to every operation, based on what the operation is. */
  @Bean
  OpenApiCustomizer standardErrorResponses() {
    return openApi -> {
      for (var pathEntry : openApi.getPaths().entrySet()) {
        String path = pathEntry.getKey();
        for (Operation operation : pathEntry.getValue().readOperations()) {
          addStandardErrors(path, operation);
          addMissingErrorExamples(operation);
        }
      }
    };
  }

  private static void addStandardErrors(String path, Operation operation) {
    ApiResponses responses = operation.getResponses();
    boolean hasInput =
        operation.getRequestBody() != null
            || (operation.getParameters() != null && !operation.getParameters().isEmpty());
    if (hasInput) {
      add(
          responses,
          "400",
          "Invalid request: VALIDATION_FAILED (with `errors[]`), MALFORMED_REQUEST or"
              + " IDEMPOTENCY_KEY_INVALID",
          ErrorCode.VALIDATION_FAILED,
          "One or more fields are invalid");
    }
    if (isSecured(operation)) {
      add(
          responses,
          "401",
          "Missing, expired or invalid token (UNAUTHORIZED)",
          ErrorCode.UNAUTHORIZED,
          "A valid access token is required");
    }
    if (path.startsWith("/api/v1/admin/")) {
      add(
          responses,
          "403",
          "Not an admin (FORBIDDEN)",
          ErrorCode.FORBIDDEN,
          "You do not have permission for this action");
    }
    if (path.contains("{id}")) {
      add(
          responses,
          "404",
          "Not found, or not yours (RESOURCE_NOT_FOUND); the two are indistinguishable on"
              + " purpose",
          ErrorCode.RESOURCE_NOT_FOUND,
          "Resource not found");
    }
    add(
        responses,
        "500",
        "Unexpected error (INTERNAL_ERROR); no internals exposed",
        ErrorCode.INTERNAL_ERROR,
        "An unexpected error occurred");
  }

  /** Public operations declare an empty security list (@SecurityRequirements()). */
  private static boolean isSecured(Operation operation) {
    return operation.getSecurity() == null || !operation.getSecurity().isEmpty();
  }

  private static void add(
      ApiResponses responses, String status, String description, ErrorCode code, String detail) {
    if (!responses.containsKey(status)) {
      responses.addApiResponse(status, problemResponse(description, code, detail));
    }
  }

  /**
   * Error responses declared on an endpoint (@ApiResponse, e.g. 409/422) carry only the shared
   * schema, whose sample is a generic 422; Swagger UI would show that for every one of them. Give
   * each its own example: the first ErrorCode its description names whose HTTP status is the
   * response code. A response that names no such code keeps no example (and fails
   * OpenApiDocumentIntegrationTest).
   */
  private static void addMissingErrorExamples(Operation operation) {
    for (var entry : operation.getResponses().entrySet()) {
      String status = entry.getKey();
      ApiResponse response = entry.getValue();
      if (!(status.startsWith("4") || status.startsWith("5")) || response.getContent() == null) {
        continue;
      }
      MediaType media = response.getContent().get(PROBLEM_JSON);
      if (media == null || media.getExample() != null) {
        continue;
      }
      documentedCode(response.getDescription(), Integer.parseInt(status))
          .ifPresent(code -> media.setExample(problemExample(code, code.title())));
    }
  }

  /** The first ErrorCode named in {@code description} (as a whole word) with this HTTP status. */
  private static Optional<ErrorCode> documentedCode(@Nullable String description, int status) {
    if (description == null) {
      return Optional.empty();
    }
    return Arrays.stream(ErrorCode.values())
        .filter(code -> code.status().value() == status)
        .filter(code -> Pattern.compile("\\b" + code.name() + "\\b").matcher(description).find())
        .min(Comparator.comparingInt(code -> description.indexOf(code.name())));
  }

  /** A problem response whose example matches its own status and code. */
  private static ApiResponse problemResponse(String description, ErrorCode code, String detail) {
    return new ApiResponse()
        .description(description)
        .content(
            new Content()
                .addMediaType(
                    PROBLEM_JSON,
                    new MediaType()
                        .schema(new Schema<>().$ref(PROBLEM_REF))
                        .example(problemExample(code, detail))));
  }

  private static Map<String, Object> problemExample(ErrorCode code, String detail) {
    var example = new LinkedHashMap<String, Object>();
    example.put("detail", detail);
    example.put("status", code.status().value());
    example.put("title", code.title());
    example.put("code", code.name());
    example.put("requestId", "6f1c2a9e-3b7d-4c55-9a51-0e2f3c8d7b14");
    if (code == ErrorCode.VALIDATION_FAILED) {
      example.put(
          "errors", List.of(Map.of("field", "amount", "message", "must be greater than 0")));
    }
    return example;
  }

  private static Schema<?> problemSchema() {
    var code =
        new StringSchema()
            ._enum(Arrays.stream(ErrorCode.values()).map(Enum::name).toList())
            .description("Stable, machine-readable error code; branch on this, not on text");
    var fieldError =
        new ObjectSchema()
            .addProperty("field", new StringSchema().example("amount"))
            .addProperty("message", new StringSchema().example("must be greater than 0"));
    return new ObjectSchema()
        .description("RFC 9457 problem details")
        .addProperty("type", new StringSchema().example("about:blank"))
        .addProperty("title", new StringSchema().example("Insufficient funds"))
        .addProperty("status", new IntegerSchema().example(422))
        .addProperty("detail", new StringSchema().example("Insufficient funds"))
        .addProperty("instance", new StringSchema().example("/api/v1/transfers"))
        .addProperty("code", code.example("INSUFFICIENT_FUNDS"))
        .addProperty(
            "requestId",
            new StringSchema()
                .description("Same as the X-Request-Id response header; quote it in support")
                .example("6f1c2a9e-3b7d-4c55-9a51-0e2f3c8d7b14"))
        .addProperty(
            "errors",
            new ArraySchema()
                .items(fieldError)
                .description("Only for VALIDATION_FAILED: one entry per invalid field"))
        .required(List.of("title", "status", "code"));
  }
}
