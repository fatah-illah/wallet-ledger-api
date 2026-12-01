package io.github.fatahillah.walletledger.common.openapi;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.fatahillah.walletledger.common.error.ErrorCode;
import io.github.fatahillah.walletledger.support.ApiClient;
import io.github.fatahillah.walletledger.support.IntegrationTest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.web.server.LocalServerPort;
import tools.jackson.databind.JsonNode;

/**
 * Pins down the published OpenAPI document, so a new or changed endpoint can't silently lose its
 * security requirement, error responses or Idempotency-Key header.
 */
@IntegrationTest
class OpenApiDocumentIntegrationTest {

  private static final Set<String> PUBLIC =
      Set.of("POST /api/v1/auth/register", "POST /api/v1/auth/login");
  private static final Set<String> IDEMPOTENT =
      Set.of("POST /api/v1/wallets/{id}/top-ups", "POST /api/v1/transfers");
  private static final Set<String> CREATED =
      Set.of(
          "POST /api/v1/auth/register",
          "POST /api/v1/wallets",
          "POST /api/v1/wallets/{id}/top-ups",
          "POST /api/v1/transfers");
  private static final Set<String> TAGS =
      Set.of("Auth", "Users", "Wallets", "Top-ups", "Transfers", "History", "Admin");

  @LocalServerPort int port;

  JsonNode doc;

  @BeforeEach
  void setUp() {
    var r = new ApiClient(port).get("/v3/api-docs", null);
    assertThat(r.status()).isEqualTo(200); // public, no token
    doc = r.json();
  }

  @Test
  void documentsEveryEndpoint() {
    assertThat(operations().keySet())
        .containsExactlyInAnyOrder(
            "POST /api/v1/auth/register",
            "POST /api/v1/auth/login",
            "GET /api/v1/me",
            "POST /api/v1/wallets",
            "GET /api/v1/wallets",
            "GET /api/v1/wallets/{id}",
            "POST /api/v1/wallets/{id}/top-ups",
            "GET /api/v1/wallets/{id}/transactions",
            "POST /api/v1/transfers",
            "GET /api/v1/transfers/{id}",
            "POST /api/v1/admin/wallets/{id}/freeze",
            "POST /api/v1/admin/wallets/{id}/unfreeze",
            "GET /api/v1/admin/reconciliation");
    assertThat(doc.get("info").get("title").asString()).isEqualTo("Wallet Ledger API");
  }

  @Test
  void bearerJwtIsRequiredEverywhereExceptRegisterAndLogin() {
    JsonNode scheme = doc.get("components").get("securitySchemes").get("bearerAuth");
    assertThat(scheme.get("type").asString()).isEqualTo("http");
    assertThat(scheme.get("scheme").asString()).isEqualTo("bearer");
    assertThat(scheme.get("bearerFormat").asString()).isEqualTo("JWT");
    assertThat(doc.get("security").get(0).has("bearerAuth")).isTrue();

    for (var entry : operations().entrySet()) {
      String name = entry.getKey();
      JsonNode op = entry.getValue();
      boolean declaredPublic = op.has("security") && op.get("security").isEmpty();
      assertThat(declaredPublic).as(name).isEqualTo(PUBLIC.contains(name));
      // Login documents its own 401 (INVALID_CREDENTIALS); register has none.
      assertThat(op.get("responses").has("401"))
          .as(name + " documents 401")
          .isEqualTo(!PUBLIC.contains(name) || name.endsWith("/login"));
    }
  }

  @Test
  void everyOperationHasATagSummaryAndStandardErrors() {
    for (var entry : operations().entrySet()) {
      String name = entry.getKey();
      JsonNode op = entry.getValue();
      assertThat(op.get("tags").get(0).asString()).as(name).isIn(TAGS);
      assertThat(op.get("summary").asString()).as(name).isNotBlank();
      JsonNode responses = op.get("responses");
      assertThat(responses.has("500")).as(name).isTrue();
      if (name.contains("{id}")) {
        assertThat(responses.has("404")).as(name).isTrue();
      }
      if (name.contains("/admin/")) {
        assertThat(responses.has("403")).as(name).isTrue();
        assertThat(op.get("tags").get(0).asString()).isEqualTo("Admin");
      }
      for (var response : responses.properties()) {
        String status = response.getKey();
        if (status.startsWith("4") || status.startsWith("5")) {
          JsonNode schema =
              response.getValue().get("content").get("application/problem+json").get("schema");
          assertThat(schema.get("$ref").asString())
              .as(name + " " + status)
              .isEqualTo("#/components/schemas/Problem");
        }
      }
    }
  }

  @Test
  void createdStatusesAreDocumented() {
    for (String name : CREATED) {
      assertThat(operations().get(name).get("responses").has("201")).as(name).isTrue();
    }
    assertThat(operations().get("POST /api/v1/wallets").get("responses").has("200")).isFalse();
  }

  @Test
  void moneyEndpointsRequireTheIdempotencyKeyAndDocumentConflicts() {
    for (var entry : operations().entrySet()) {
      String name = entry.getKey();
      JsonNode op = entry.getValue();
      boolean hasKey = false;
      for (JsonNode p : parameters(op)) {
        if (p.get("name").asString().equals("Idempotency-Key")) {
          hasKey = true;
          assertThat(p.get("in").asString()).isEqualTo("header");
          assertThat(p.get("required").asBoolean()).as(name).isTrue();
        }
      }
      assertThat(hasKey).as(name).isEqualTo(IDEMPOTENT.contains(name));
      if (IDEMPOTENT.contains(name)) {
        JsonNode responses = op.get("responses");
        assertThat(responses.has("409")).as(name).isTrue();
        assertThat(responses.get("422").get("description").asString())
            .contains("IDEMPOTENCY_KEY_REUSED");
        assertThat(responses.get("201").get("headers").has("Idempotent-Replayed")).isTrue();
      }
    }
  }

  @Test
  void problemSchemaListsEveryErrorCode() {
    JsonNode problem = doc.get("components").get("schemas").get("Problem");
    List<String> codes = new ArrayList<>();
    problem.get("properties").get("code").get("enum").forEach(c -> codes.add(c.asString()));

    assertThat(codes)
        .containsExactlyInAnyOrderElementsOf(
            Arrays.stream(ErrorCode.values()).map(Enum::name).toList());
    assertThat(problem.get("properties").has("requestId")).isTrue();
    assertThat(problem.get("properties").has("errors")).isTrue();
  }

  @Test
  void requestBodiesCarryExamplesAndTheTokenNeverLeaksAsAParameter() {
    JsonNode schemas = doc.get("components").get("schemas");
    JsonNode transfer = schemas.get("TransferRequest").get("properties");
    assertThat(transfer.get("toWalletNumber").get("example").asString()).isEqualTo("1234567897");
    JsonNode topUp = schemas.get("TopUpRequest").get("properties");
    assertThat(topUp.get("amount").get("example").asLong()).isEqualTo(150_000);
    assertThat(schemas.get("RegisterRequest").get("properties").get("email").has("example"))
        .isTrue();

    // The injected Jwt principal is not something a client sends.
    for (var entry : operations().entrySet()) {
      for (JsonNode p : parameters(entry.getValue())) {
        assertThat(p.get("name").asString()).as(entry.getKey()).isNotIn("jwt", "principal");
      }
    }
  }

  @Test
  void operationIdsAreExplicitAndSuccessBodiesAreJson() {
    List<String> ids = new ArrayList<>();
    for (var entry : operations().entrySet()) {
      String id = entry.getValue().get("operationId").asString();
      assertThat(id).as(entry.getKey()).matches("[a-z][A-Za-z]+"); // no generated "_1" suffixes
      ids.add(id);
      for (var response : entry.getValue().get("responses").properties()) {
        if (response.getKey().startsWith("2") && response.getValue().has("content")) {
          assertThat(response.getValue().get("content").has("application/json"))
              .as(entry.getKey() + " " + response.getKey())
              .isTrue();
        }
      }
    }
    assertThat(ids).doesNotHaveDuplicates();
  }

  @Test
  void eachStandardErrorExampleMatchesItsOwnStatus() {
    JsonNode me = operations().get("GET /api/v1/me").get("responses");
    JsonNode unauthorized = me.get("401").get("content").get("application/problem+json");
    assertThat(unauthorized.get("example").get("code").asString()).isEqualTo("UNAUTHORIZED");
    assertThat(unauthorized.get("example").get("status").asInt()).isEqualTo(401);

    JsonNode admin = operations().get("GET /api/v1/admin/reconciliation").get("responses");
    JsonNode forbidden = admin.get("403").get("content").get("application/problem+json");
    assertThat(forbidden.get("example").get("code").asString()).isEqualTo("FORBIDDEN");
  }

  @Test
  void serverUrlIsRelativeSoTryItOutCallsThePagesOwnOrigin() {
    // An absolute URL such as http://localhost:8080 breaks "Try it out" behind a proxy
    // (Codespaces port forwarding): the browser would call localhost instead of the proxy.
    assertThat(doc.get("servers")).hasSize(1);
    assertThat(doc.get("servers").get(0).get("url").asString()).isEqualTo("/");
  }

  /**
   * Every error response carries an example, and the example belongs to that response: its status
   * is the response code, its code is a real ErrorCode with that HTTP status, and it is one of the
   * codes the response documents (named in its description).
   */
  @Test
  void everyErrorExampleMatchesItsResponse() {
    List<String> problems = new ArrayList<>();
    for (var entry : operations().entrySet()) {
      for (var response : entry.getValue().get("responses").properties()) {
        String status = response.getKey();
        if (!status.startsWith("4") && !status.startsWith("5")) {
          continue;
        }
        String where = entry.getKey() + " " + status;
        JsonNode media = response.getValue().get("content").get("application/problem+json");
        JsonNode example = media == null ? null : media.get("example");
        if (example == null) {
          problems.add(where + ": no example");
          continue;
        }
        int exampleStatus = example.get("status").asInt();
        String code = example.get("code").asString();
        if (exampleStatus != Integer.parseInt(status)) {
          problems.add(where + ": example has status " + exampleStatus + " (" + code + ")");
        }
        ErrorCode errorCode =
            Arrays.stream(ErrorCode.values())
                .filter(c -> c.name().equals(code))
                .findFirst()
                .orElse(null);
        if (errorCode == null) {
          problems.add(where + ": example code " + code + " is not an ErrorCode");
        } else if (errorCode.status().value() != Integer.parseInt(status)) {
          problems.add(where + ": " + code + " is a " + errorCode.status().value() + " code");
        }
        if (!response.getValue().get("description").asString().contains(code)) {
          problems.add(where + ": example code " + code + " is not documented by this response");
        }
      }
    }
    assertThat(problems).isEmpty();
  }

  @Test
  void swaggerUiKeepsTheAuthorizationAcrossReloads() {
    var config = new ApiClient(port).get("/v3/api-docs/swagger-config", null);
    assertThat(config.status()).isEqualTo(200);
    assertThat(config.json().get("persistAuthorization").asBoolean()).isTrue();
  }

  // ---- helpers --------------------------------------------------------------------------------

  /** "METHOD /path" → operation object. */
  private Map<String, JsonNode> operations() {
    var ops = new LinkedHashMap<String, JsonNode>();
    for (var path : doc.get("paths").properties()) {
      for (var op : path.getValue().properties()) {
        ops.put(op.getKey().toUpperCase() + " " + path.getKey(), op.getValue());
      }
    }
    return ops;
  }

  private static Iterable<JsonNode> parameters(JsonNode operation) {
    JsonNode parameters = operation.get("parameters");
    return parameters == null ? List.of() : parameters;
  }
}
