package io.github.fatahillah.walletledger.common.security;

import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import java.security.KeyPair;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimNames;
import org.springframework.security.oauth2.jwt.JwtClaimValidator;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;

/**
 * RS256 access tokens. This service both issues tokens (login) and validates them (resource
 * server), so it holds the key pair; the decoder only ever uses the public key.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(JwtProperties.class)
public class JwtConfig {

  private static final Logger log = LoggerFactory.getLogger(JwtConfig.class);

  @Bean
  RSAKey jwtSigningKey(JwtProperties props) {
    KeyPair pair = RsaKeys.fromConfig(props.privateKey());
    if (pair == null) {
      log.warn(
          "JWT_PRIVATE_KEY is not set: generated a temporary RSA key. Tokens become invalid on"
              + " restart. Set JWT_PRIVATE_KEY outside local development.");
      pair = RsaKeys.generate();
    }
    try {
      RSAKey key =
          new RSAKey.Builder((RSAPublicKey) pair.getPublic())
              .privateKey((RSAPrivateKey) pair.getPrivate())
              .build();
      return new RSAKey.Builder(key).keyID(key.computeThumbprint().toString()).build();
    } catch (com.nimbusds.jose.JOSEException e) {
      throw new IllegalStateException("Cannot build JWK from RSA key", e);
    }
  }

  @Bean
  JwtEncoder jwtEncoder(RSAKey jwtSigningKey) {
    return new NimbusJwtEncoder(new ImmutableJWKSet<>(new JWKSet(jwtSigningKey)));
  }

  @Bean
  JwtDecoder jwtDecoder(RSAKey jwtSigningKey, JwtProperties props) throws Exception {
    NimbusJwtDecoder decoder =
        NimbusJwtDecoder.withPublicKey(jwtSigningKey.toRSAPublicKey())
            .signatureAlgorithm(SignatureAlgorithm.RS256)
            .build();
    decoder.setJwtValidator(tokenValidator(props));
    return decoder;
  }

  /** Signature is checked by the decoder; these check exp/nbf (60s skew), iss and aud. */
  static OAuth2TokenValidator<Jwt> tokenValidator(JwtProperties props) {
    OAuth2TokenValidator<Jwt> audience =
        new JwtClaimValidator<List<String>>(
            JwtClaimNames.AUD, aud -> aud != null && aud.contains(props.audience()));
    return new DelegatingOAuth2TokenValidator<>(
        JwtValidators.createDefaultWithIssuer(props.issuer()), audience);
  }
}
