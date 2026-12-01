package io.github.fatahillah.walletledger.common.security;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * @param issuer value of the {@code iss} claim; tokens with another issuer are rejected
 * @param audience value of the {@code aud} claim; tokens without it are rejected
 * @param accessTokenTtl lifetime of an access token
 * @param privateKey RSA private key (PKCS#8, PEM or single-line base64). Blank = generate a
 *     throw-away key at startup (local development only; tokens die on restart).
 */
@Validated
@ConfigurationProperties("app.security.jwt")
public record JwtProperties(
    @NotBlank String issuer,
    @NotBlank String audience,
    @NotNull Duration accessTokenTtl,
    @Nullable String privateKey) {

  /** Never print the key. */
  @Override
  public String toString() {
    return "JwtProperties[issuer=%s, audience=%s, accessTokenTtl=%s, privateKey=%s]"
        .formatted(
            issuer,
            audience,
            accessTokenTtl,
            privateKey == null || privateKey.isBlank() ? "<generated>" : "<redacted>");
  }
}
