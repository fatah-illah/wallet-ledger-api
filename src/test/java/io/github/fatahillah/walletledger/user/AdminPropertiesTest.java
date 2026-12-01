package io.github.fatahillah.walletledger.user;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.validation.autoconfigure.ValidationAutoConfiguration;
import org.springframework.context.annotation.Configuration;

/** Startup must fail fast on a missing/weak admin password, without printing the password. */
class AdminPropertiesTest {

  private final ApplicationContextRunner runner =
      new ApplicationContextRunner()
          .withConfiguration(AutoConfigurations.of(ValidationAutoConfiguration.class))
          .withUserConfiguration(PropsConfig.class)
          .withPropertyValues("app.admin.email=admin@test.local", "app.admin.full-name=Admin");

  @Test
  void missingPasswordFailsStartup() {
    runner.run(ctx -> {
      assertThat(ctx).hasFailed();
      assertThat(ctx.getStartupFailure())
          .rootCause()
          .hasMessageContaining("ADMIN_PASSWORD (app.admin.password) must be set");
    });
  }

  @Test
  void blankPasswordFailsStartup() {
    runner.withPropertyValues("app.admin.password=   ").run(ctx -> assertThat(ctx).hasFailed());
  }

  @Test
  void tooShortPasswordFailsStartupWithoutRevealingIt() {
    runner
        .withPropertyValues("app.admin.password=short-pw")
        .run(ctx -> {
          assertThat(ctx).hasFailed();
          Throwable failure = ctx.getStartupFailure();
          assertThat(failure).rootCause().hasMessageContaining("must be 12-128 characters");
          for (Throwable t = failure; t != null; t = t.getCause()) {
            assertThat(String.valueOf(t.getMessage())).doesNotContain("short-pw");
          }
        });
  }

  @Test
  void validPasswordStartsAndToStringRedactsIt() {
    runner
        .withPropertyValues("app.admin.password=a-strong-password-1")
        .run(ctx -> {
          assertThat(ctx).hasNotFailed();
          assertThat(ctx.getBean(AdminProperties.class).toString())
              .doesNotContain("a-strong-password-1")
              .contains("<redacted>");
        });
  }

  @Configuration(proxyBeanMethods = false)
  @EnableConfigurationProperties(AdminProperties.class)
  static class PropsConfig {}
}
