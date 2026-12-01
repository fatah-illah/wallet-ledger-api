package io.github.fatahillah.walletledger.support;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PostgresImageTest {

  @Test
  void composePinsAnExactPostgresVersion() {
    // An exact major.minor tag, never "latest" or a bare major like "18".
    assertThat(PostgresImage.fromCompose()).matches("postgres:\\d+\\.\\d+-alpine");
  }

  @Test
  void failsLoudlyWhenComposeHasNoPostgresImage(@TempDir Path dir) throws Exception {
    var compose = Files.writeString(dir.resolve("compose.yaml"), "services: {}\n");
    assertThatThrownBy(() -> PostgresImage.fromCompose(compose))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("postgres");
  }
}
