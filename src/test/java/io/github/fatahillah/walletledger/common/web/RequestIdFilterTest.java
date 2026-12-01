package io.github.fatahillah.walletledger.common.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

class RequestIdFilterTest {

  @Test
  void keepsAWellFormedIncomingId() {
    assertThat(RequestIdFilter.resolve("client-abc_123.x")).isEqualTo("client-abc_123.x");
  }

  @ParameterizedTest
  @NullAndEmptySource
  @ValueSource(strings = {"has space", "line\r\nbreak", "quote\"", "{json}"})
  void replacesMissingOrUnsafeIdsWithAUuid(String incoming) {
    String resolved = RequestIdFilter.resolve(incoming);
    assertThat(resolved).isNotEqualTo(incoming);
    assertThat(UUID.fromString(resolved)).isNotNull();
  }

  @Test
  void replacesOverlongIds() {
    String tooLong = "a".repeat(65);
    assertThat(RequestIdFilter.resolve(tooLong)).isNotEqualTo(tooLong).hasSize(36);
  }
}
