package io.github.fatahillah.walletledger.auth;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.fatahillah.walletledger.support.ApiClient;
import io.github.fatahillah.walletledger.support.IntegrationTest;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@IntegrationTest
@ExtendWith(OutputCaptureExtension.class)
class AuthIntegrationTest {

  static final String PASSWORD = "correct-horse-battery-1";

  @LocalServerPort int port;
  @Autowired JdbcTemplate jdbc;
  ApiClient api;

  @BeforeEach
  void setUp() {
    api = new ApiClient(port);
  }

  @Test
  void registerReturnsUserAndTokenButNeverThePassword() {
    String local = "New.User." + System.nanoTime();
    var r =
        api.post(
            "/api/v1/auth/register",
            """
            {"email":"%s@Test.LOCAL","password":"%s","fullName":"New User"}\
            """
                .formatted(local, PASSWORD),
            null);

    assertThat(r.status()).isEqualTo(201);
    JsonNode body = r.json();
    // Stored and returned lower-case, so uniqueness is case-insensitive.
    assertThat(body.get("user").get("email").asString())
        .isEqualTo(local.toLowerCase() + "@test.local");
    assertThat(body.get("user").get("role").asString()).isEqualTo("USER");
    assertThat(body.get("tokenType").asString()).isEqualTo("Bearer");
    assertThat(body.get("expiresIn").asLong()).isEqualTo(900);
    assertThat(r.body()).doesNotContain(PASSWORD).doesNotContainIgnoringCase("hash");
  }

  @Test
  void passwordIsStoredAsArgon2idHash() {
    var user = api.registerNewUser(PASSWORD).get("user");
    String hash =
        jdbc.queryForObject(
            "SELECT password_hash FROM users WHERE email = ?",
            String.class,
            user.get("email").asString());
    assertThat(hash).startsWith("{argon2}$argon2id$").doesNotContain(PASSWORD);
  }

  @Test
  void duplicateEmailIsRejectedCaseInsensitively() {
    String email = api.registerNewUser(PASSWORD).get("user").get("email").asString();

    var r =
        api.post(
            "/api/v1/auth/register",
            """
            {"email":"%s","password":"%s","fullName":"Someone"}\
            """
                .formatted(email.toUpperCase(), PASSWORD),
            null);

    assertThat(r.status()).isEqualTo(409);
    assertThat(r.json().get("code").asString()).isEqualTo("EMAIL_ALREADY_REGISTERED");
  }

  @Test
  void weakRegistrationInputIsRejected() {
    var r =
        api.post(
            "/api/v1/auth/register",
            """
            {"email":"not-an-email","password":"short","fullName":""}\
            """,
            null);

    assertThat(r.status()).isEqualTo(400);
    assertThat(r.json().get("code").asString()).isEqualTo("VALIDATION_FAILED");
    assertThat(r.body()).contains("\"email\"", "\"password\"", "\"fullName\"");
  }

  @Test
  void loginReturnsATokenThatWorksOnMe() {
    String email = api.registerNewUser(PASSWORD).get("user").get("email").asString();

    var login = api.post("/api/v1/auth/login", loginJson(email, PASSWORD), null);
    assertThat(login.status()).isEqualTo(200);
    String token = login.json().get("accessToken").asString();

    var me = api.get("/api/v1/me", token);
    assertThat(me.status()).isEqualTo(200);
    assertThat(me.json().get("email").asString()).isEqualTo(email);
  }

  @Test
  void loginFailsIdenticallyForUnknownEmailAndWrongPassword() {
    String email = api.registerNewUser(PASSWORD).get("user").get("email").asString();

    var wrongPassword =
        api.post("/api/v1/auth/login", loginJson(email, "wrong-password-123"), null);
    var unknownEmail =
        api.post("/api/v1/auth/login", loginJson("nobody@test.local", PASSWORD), null);

    for (var r : new ApiClient.Response[] {wrongPassword, unknownEmail}) {
      assertThat(r.status()).isEqualTo(401);
      assertThat(r.json().get("code").asString()).isEqualTo("INVALID_CREDENTIALS");
    }
    // Same body apart from the per-request id.
    assertThat(withoutRequestId(wrongPassword.json()))
        .isEqualTo(withoutRequestId(unknownEmail.json()));
  }

  @Test
  void accessTokenIsRs256WithFifteenMinuteLifetimeIssuerAndAudience() {
    String token = api.registerNewUser(PASSWORD).get("accessToken").asString();
    String[] parts = token.split("\\.");
    JsonNode header = decodePart(parts[0]);
    JsonNode claims = decodePart(parts[1]);

    assertThat(header.get("alg").asString()).isEqualTo("RS256");
    assertThat(header.get("kid").asString()).isNotBlank();
    assertThat(claims.get("iss").asString()).isEqualTo("wallet-ledger-api");
    assertThat(claims.get("aud").toString()).contains("wallet-ledger-api");
    assertThat(claims.get("exp").asLong() - claims.get("iat").asLong()).isEqualTo(900);
    assertThat(claims.get("roles").toString()).isEqualTo("[\"USER\"]");
  }

  @Test
  void passwordsAndTokensAreNeverLogged(CapturedOutput output) {
    String password = "never-log-this-password-42";
    JsonNode registered = api.registerNewUser(password);
    String email = registered.get("user").get("email").asString();
    var login = api.post("/api/v1/auth/login", loginJson(email, password), null);
    String token = login.json().get("accessToken").asString();
    api.get("/api/v1/me", token);
    api.post("/api/v1/auth/login", loginJson(email, "wrong-but-also-secret-1"), null);

    assertThat(output.getAll())
        .doesNotContain(password)
        .doesNotContain("wrong-but-also-secret-1")
        .doesNotContain(token)
        .doesNotContain(registered.get("accessToken").asString());
  }

  static String loginJson(String email, String password) {
    return """
    {"email":"%s","password":"%s"}\
    """
        .formatted(email, password);
  }

  private static JsonNode decodePart(String base64Url) {
    String json = new String(Base64.getUrlDecoder().decode(base64Url), StandardCharsets.UTF_8);
    return JsonMapper.builder().build().readTree(json);
  }

  private static JsonNode withoutRequestId(JsonNode problem) {
    var copy = problem.deepCopy();
    ((tools.jackson.databind.node.ObjectNode) copy).remove("requestId");
    return copy;
  }
}
