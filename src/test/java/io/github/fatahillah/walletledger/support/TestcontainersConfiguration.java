package io.github.fatahillah.walletledger.support;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.DynamicPropertyRegistrar;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * One PostgreSQL container per test JVM. Spring's test-context cache keeps the context (and so this
 * bean) alive across test classes that share the same configuration.
 *
 * <p>Connected like production: Flyway migrates as the container's owner (superuser) role, and the
 * app connects as the least-privilege role that V4__app_role.sql creates. Tests that need the owner
 * (raw SQL against the triggers) use {@link OwnerDatabase}.
 */
@TestConfiguration(proxyBeanMethods = false)
public class TestcontainersConfiguration {

  public static final String APP_DB_USER = "walletledger_app";
  public static final String APP_DB_PASSWORD = "test-app-db-password";

  @Bean
  PostgreSQLContainer postgres() {
    return new PostgreSQLContainer(DockerImageName.parse(PostgresImage.fromCompose()));
  }

  @Bean
  DynamicPropertyRegistrar databaseProperties(PostgreSQLContainer postgres) {
    return registry -> {
      registry.add("spring.datasource.url", postgres::getJdbcUrl);
      registry.add("spring.datasource.username", () -> APP_DB_USER);
      registry.add("spring.datasource.password", () -> APP_DB_PASSWORD);
      registry.add("spring.flyway.user", postgres::getUsername);
      registry.add("spring.flyway.password", postgres::getPassword);
    };
  }

  @Bean
  OwnerDatabase ownerDatabase(PostgreSQLContainer postgres) {
    return new OwnerDatabase(postgres);
  }
}
