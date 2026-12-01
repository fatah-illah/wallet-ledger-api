package io.github.fatahillah.walletledger.user;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * The admin account created at startup. Startup fails if the password is missing or too short, so
 * the app can never run with an admin that has no or a default password.
 *
 * <p>The password is checked in the constructor, not with {@code @NotBlank}/{@code @Size}, because
 * bean-validation failures print the rejected value in the startup error, which would leak it.
 */
@Validated
@ConfigurationProperties("app.admin")
public record AdminProperties(
    @NotBlank @Email String email, String password, @NotBlank String fullName) {

  static final int MIN_PASSWORD_LENGTH = 12;
  static final int MAX_PASSWORD_LENGTH = 128;

  public AdminProperties(String email, @Nullable String password, String fullName) {
    if (password == null || password.isBlank()) {
      throw new IllegalArgumentException("ADMIN_PASSWORD (app.admin.password) must be set");
    }
    if (password.length() < MIN_PASSWORD_LENGTH || password.length() > MAX_PASSWORD_LENGTH) {
      throw new IllegalArgumentException(
          "ADMIN_PASSWORD (app.admin.password) must be %d-%d characters"
              .formatted(MIN_PASSWORD_LENGTH, MAX_PASSWORD_LENGTH));
    }
    this.email = email;
    this.password = password;
    this.fullName = fullName;
  }

  /** Never print the password. */
  @Override
  public String toString() {
    return "AdminProperties[email=" + email + ", password=<redacted>, fullName=" + fullName + "]";
  }
}
