package io.github.fatahillah.walletledger.user;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.fatahillah.walletledger.support.ApiClient;
import io.github.fatahillah.walletledger.support.IntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;

@IntegrationTest
class AdminBootstrapIntegrationTest {

  @LocalServerPort int port;
  @Autowired JdbcTemplate jdbc;
  @Autowired AdminBootstrap bootstrap;
  @Autowired UserRepository users;
  @Autowired PasswordEncoder passwordEncoder;

  @Test
  void adminIsCreatedOnStartupAndCanLogIn() {
    assertThat(adminRow("role")).isEqualTo("ADMIN");
    assertThat(adminRow("password_hash")).startsWith("{argon2}$argon2id$");

    var login =
        new ApiClient(port)
            .post(
                "/api/v1/auth/login",
                """
                {"email":"%s","password":"%s"}\
                """
                    .formatted(IntegrationTest.ADMIN_EMAIL, IntegrationTest.ADMIN_PASSWORD),
                null);
    assertThat(login.status()).isEqualTo(200);
    assertThat(login.json().get("user").get("role").asString()).isEqualTo("ADMIN");
  }

  @Test
  void runningAgainDoesNotDuplicateOrChangeTheAdmin() {
    String hashBefore = adminRow("password_hash");

    assertThat(bootstrap.ensureAdmin()).isFalse();
    assertThat(bootstrap.ensureAdmin()).isFalse();

    assertThat(adminCount()).isEqualTo(1);
    assertThat(adminRow("password_hash")).isEqualTo(hashBefore);
  }

  @Test
  void restartWithADifferentPasswordDoesNotResetTheExistingAdmin() {
    String hashBefore = adminRow("password_hash");
    var restarted =
        new AdminBootstrap(
            new AdminProperties(IntegrationTest.ADMIN_EMAIL, "a-different-password-9", "Admin"),
            users,
            passwordEncoder);

    assertThat(restarted.ensureAdmin()).isFalse();

    assertThat(adminCount()).isEqualTo(1);
    assertThat(adminRow("password_hash")).isEqualTo(hashBefore);
  }

  private String adminRow(String column) {
    return jdbc.queryForObject(
        "SELECT " + column + " FROM users WHERE email = ?",
        String.class,
        IntegrationTest.ADMIN_EMAIL);
  }

  private int adminCount() {
    Integer n =
        jdbc.queryForObject(
            "SELECT count(*) FROM users WHERE email = ?",
            Integer.class,
            IntegrationTest.ADMIN_EMAIL);
    return n == null ? 0 : n;
  }
}
