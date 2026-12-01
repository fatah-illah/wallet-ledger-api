package io.github.fatahillah.walletledger;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.fatahillah.walletledger.support.IntegrationTest;
import io.github.fatahillah.walletledger.support.PostgresImage;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

@IntegrationTest
class DatabaseMigrationTest {

  @Autowired JdbcTemplate jdbc;

  @Test
  void flywayAppliedBaselineMigration() {
    var applied =
        jdbc.queryForList(
            "SELECT version FROM flyway_schema_history WHERE success ORDER BY installed_rank",
            String.class);
    assertThat(applied).startsWith("1");
  }

  @Test
  void testsRunOnTheSamePostgresVersionAsCompose() {
    var tag = PostgresImage.fromCompose(); // e.g. postgres:18.7-alpine
    var expectedVersion = tag.substring(tag.indexOf(':') + 1, tag.indexOf('-'));
    var serverVersion = jdbc.queryForObject("SHOW server_version", String.class);
    assertThat(serverVersion).startsWith(expectedVersion);
  }
}
