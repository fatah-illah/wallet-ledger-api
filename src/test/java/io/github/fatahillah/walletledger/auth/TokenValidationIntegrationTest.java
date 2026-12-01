package io.github.fatahillah.walletledger.auth;

import static org.assertj.core.api.Assertions.assertThat;

import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import io.github.fatahillah.walletledger.common.security.SecurityConfig;
import io.github.fatahillah.walletledger.support.ApiClient;
import io.github.fatahillah.walletledger.support.IntegrationTest;
import java.nio.charset.StandardCharsets;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.function.Consumer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;

/** Every kind of bad token must give the same 401 ProblemDetail. */
@IntegrationTest
class TokenValidationIntegrationTest {

  @LocalServerPort int port;
  @Autowired JwtEncoder appEncoder;
  ApiClient api;
  String userId;

  @BeforeEach
  void setUp() {
    api = new ApiClient(port);
    userId = api.registerNewUser("token-test-password-1").get("user").get("id").asString();
  }

  @Test
  void validTokenIsAccepted() {
    assertThat(api.get("/api/v1/me", sign(appEncoder, c -> {})).status()).isEqualTo(200);
  }

  @Test
  void missingTokenIsRejected() {
    assertUnauthorized(api.get("/api/v1/me", null));
  }

  @Test
  void expiredTokenIsRejected() {
    Instant past = Instant.now().minus(Duration.ofMinutes(30));
    // Expired 15 minutes ago: far beyond the 60 s clock-skew allowance.
    String token =
        sign(
            appEncoder,
            c -> c.issuedAt(past).notBefore(past).expiresAt(past.plus(Duration.ofMinutes(15))));
    assertUnauthorized(api.get("/api/v1/me", token));
  }

  @Test
  void tamperedPayloadIsRejected() {
    String[] parts = sign(appEncoder, c -> {}).split("\\.");
    String forgedClaims =
        new String(Base64.getUrlDecoder().decode(parts[1]), StandardCharsets.UTF_8)
            .replace("\"USER\"", "\"ADMIN\"");
    String forged =
        parts[0]
            + "."
            + Base64.getUrlEncoder()
                .withoutPadding()
                .encodeToString(forgedClaims.getBytes(StandardCharsets.UTF_8))
            + "."
            + parts[2];
    assertUnauthorized(api.get("/api/v1/me", forged));
  }

  @Test
  void tamperedSignatureIsRejected() {
    String token = sign(appEncoder, c -> {});
    char last = token.charAt(token.length() - 2);
    String tampered =
        token.substring(0, token.length() - 2)
            + (last == 'A' ? 'B' : 'A')
            + token.charAt(token.length() - 1);
    assertUnauthorized(api.get("/api/v1/me", tampered));
  }

  @Test
  void wrongIssuerIsRejected() {
    assertUnauthorized(
        api.get("/api/v1/me", sign(appEncoder, c -> c.issuer("https://evil.example"))));
  }

  @Test
  void wrongAudienceIsRejected() {
    assertUnauthorized(
        api.get("/api/v1/me", sign(appEncoder, c -> c.audience(List.of("another-service")))));
  }

  @Test
  void tokenSignedWithAnotherKeyIsRejected() throws Exception {
    var generator = KeyPairGenerator.getInstance("RSA");
    generator.initialize(2048);
    var pair = generator.generateKeyPair();
    var attackerKey =
        new RSAKey.Builder((RSAPublicKey) pair.getPublic())
            .privateKey((RSAPrivateKey) pair.getPrivate())
            .keyID("attacker")
            .build();
    var attackerEncoder = new NimbusJwtEncoder(new ImmutableJWKSet<>(new JWKSet(attackerKey)));

    assertUnauthorized(api.get("/api/v1/me", sign(attackerEncoder, c -> {})));
  }

  @Test
  void unsignedAlgNoneTokenIsRejected() {
    String[] parts = sign(appEncoder, c -> {}).split("\\.");
    String noneHeader =
        Base64.getUrlEncoder()
            .withoutPadding()
            .encodeToString("{\"alg\":\"none\",\"typ\":\"JWT\"}".getBytes(StandardCharsets.UTF_8));
    assertUnauthorized(api.get("/api/v1/me", noneHeader + "." + parts[1] + "."));
  }

  @Test
  void userRoleCannotReachAdminEndpoints() {
    var r = api.get("/api/v1/admin/anything", sign(appEncoder, c -> {}));
    assertThat(r.status()).isEqualTo(403);
    assertThat(r.json().get("code").asString()).isEqualTo("FORBIDDEN");
  }

  @Test
  void adminRolePassesTheAdminGate() {
    String adminToken =
        sign(appEncoder, c -> c.claim(SecurityConfig.ROLES_CLAIM, List.of("ADMIN")));
    // No admin endpoints exist yet, so getting past security means a 404, not a 403.
    assertThat(api.get("/api/v1/admin/anything", adminToken).status()).isEqualTo(404);
  }

  /** A token like the app issues; {@code customize} changes one aspect of it. */
  private String sign(JwtEncoder encoder, Consumer<JwtClaimsSet.Builder> customize) {
    Instant now = Instant.now();
    JwtClaimsSet.Builder claims =
        JwtClaimsSet.builder()
            .issuer("wallet-ledger-api")
            .audience(List.of("wallet-ledger-api"))
            .subject(userId)
            .issuedAt(now)
            .notBefore(now)
            .expiresAt(now.plus(Duration.ofMinutes(15)))
            .claim(SecurityConfig.ROLES_CLAIM, List.of("USER"));
    customize.accept(claims);
    JwsHeader header = JwsHeader.with(SignatureAlgorithm.RS256).build();
    return encoder.encode(JwtEncoderParameters.from(header, claims.build())).getTokenValue();
  }

  private static void assertUnauthorized(ApiClient.Response r) {
    assertThat(r.status()).isEqualTo(401);
    assertThat(r.header("Content-Type")).startsWith("application/problem+json");
    assertThat(r.header("WWW-Authenticate")).startsWith("Bearer");
    assertThat(r.json().get("code").asString()).isEqualTo("UNAUTHORIZED");
    assertThat(r.json().get("detail").asString()).isEqualTo("A valid access token is required");
    assertThat(r.json().get("requestId").asString()).isEqualTo(r.header("X-Request-Id"));
  }
}
