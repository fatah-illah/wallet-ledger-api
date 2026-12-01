package io.github.fatahillah.walletledger;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.fatahillah.walletledger.support.IntegrationTest;
import io.github.fatahillah.walletledger.support.OwnerDatabase;
import io.github.fatahillah.walletledger.support.PostgresImage;
import io.github.fatahillah.walletledger.support.TestcontainersConfiguration;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

@IntegrationTest
class DatabaseMigrationTest {

  @Autowired JdbcTemplate jdbc;
  @Autowired OwnerDatabase owner;

  @Test
  void flywayAppliedBaselineMigration() {
    // The migration history belongs to the owner; the app role can't read it.
    var applied =
        owner
            .jdbc()
            .queryForList(
                "SELECT version FROM flyway_schema_history WHERE success ORDER BY installed_rank",
                String.class);
    assertThat(applied).startsWith("1");
  }

  @Test
  void migrationsRanAsTheOwnerAndTheAppConnectsAsItsOwnRole() {
    var installedBy =
        owner
            .jdbc()
            .queryForList("SELECT DISTINCT installed_by FROM flyway_schema_history", String.class);
    assertThat(installedBy).containsExactly(owner.user());

    assertThat(jdbc.queryForObject("SELECT current_user", String.class))
        .isEqualTo(TestcontainersConfiguration.APP_DB_USER)
        .isNotEqualTo(owner.user());
  }

  @Test
  void testsRunOnTheSamePostgresVersionAsCompose() {
    var tag = PostgresImage.fromCompose(); // e.g. postgres:18.7-alpine
    var expectedVersion = tag.substring(tag.indexOf(':') + 1, tag.indexOf('-'));
    var serverVersion = jdbc.queryForObject("SHOW server_version", String.class);
    assertThat(serverVersion).startsWith(expectedVersion);
  }
}
