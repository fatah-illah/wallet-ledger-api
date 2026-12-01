package io.github.fatahillah.walletledger.common.security;

import java.util.Map;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.crypto.argon2.Argon2PasswordEncoder;
import org.springframework.security.crypto.password.DelegatingPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

@Configuration(proxyBeanMethods = false)
public class PasswordConfig {

  /**
   * Argon2id with the OWASP Password Storage Cheat Sheet minimum (m=19 MiB, t=2, p=1). Wrapped in a
   * DelegatingPasswordEncoder so hashes are stored as "{argon2}..." and the algorithm or its
   * parameters can be changed later without breaking existing passwords.
   */
  @Bean
  PasswordEncoder passwordEncoder() {
    var argon2 = new Argon2PasswordEncoder(16, 32, 1, 19 * 1024, 2);
    return new DelegatingPasswordEncoder("argon2", Map.of("argon2", argon2));
  }
}
