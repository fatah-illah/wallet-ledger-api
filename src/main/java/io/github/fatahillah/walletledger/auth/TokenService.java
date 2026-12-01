package io.github.fatahillah.walletledger.auth;

import io.github.fatahillah.walletledger.common.security.JwtProperties;
import io.github.fatahillah.walletledger.common.security.SecurityConfig;
import io.github.fatahillah.walletledger.user.User;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.stereotype.Service;

@Service
public class TokenService {

  private final JwtEncoder encoder;
  private final JwtProperties props;

  TokenService(JwtEncoder encoder, JwtProperties props) {
    this.encoder = encoder;
    this.props = props;
  }

  public AccessToken issue(User user) {
    Instant now = Instant.now();
    Instant expiresAt = now.plus(props.accessTokenTtl());
    JwtClaimsSet claims =
        JwtClaimsSet.builder()
            .issuer(props.issuer())
            .audience(List.of(props.audience()))
            .subject(user.getId().toString())
            .issuedAt(now)
            .notBefore(now)
            .expiresAt(expiresAt)
            .id(UUID.randomUUID().toString())
            .claim(SecurityConfig.ROLES_CLAIM, List.of(user.getRole().name()))
            .build();
    JwsHeader header = JwsHeader.with(SignatureAlgorithm.RS256).type("JWT").build();
    String value = encoder.encode(JwtEncoderParameters.from(header, claims)).getTokenValue();
    return new AccessToken(value, props.accessTokenTtl().toSeconds());
  }

  public record AccessToken(String value, long expiresInSeconds) {
    @Override
    public String toString() {
      return "AccessToken[<redacted>, expiresIn=" + expiresInSeconds + "s]";
    }
  }
}
