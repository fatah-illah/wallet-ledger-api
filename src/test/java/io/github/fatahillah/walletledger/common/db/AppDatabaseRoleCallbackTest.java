package io.github.fatahillah.walletledger.common.db;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

/** Startup must fail fast on a bad app-role setup, without printing the password. */
class AppDatabaseRoleCallbackTest {

  @Test
  void validSettingsAreAccepted() {
    assertThatCode(
            () -> AppDatabaseRoleCallback.validate("walletledger_app", "app-pw-1", "walletledger"))
        .doesNotThrowAnyException();
  }

  @Test
  void missingAppPasswordFailsWithoutAValue() {
    assertThatThrownBy(() -> AppDatabaseRoleCallback.validate("walletledger_app", " ", "owner"))
        .hasMessage("POSTGRES_APP_PASSWORD (spring.datasource.password) must be set");
  }

  @Test
  void appMustNotConnectAsTheOwner() {
    assertThatThrownBy(
            () -> AppDatabaseRoleCallback.validate("walletledger", "secret-pw-1", "walletledger"))
        .hasMessageContaining("must not connect as the owner role")
        .hasMessageNotContaining("secret-pw-1");
    assertThatThrownBy(() -> AppDatabaseRoleCallback.validate("walletledger_app", "pw", ""))
        .hasMessageContaining("must not connect as the owner role");
  }

  @Test
  void roleNameMustBeASimpleIdentifier() {
    assertThatThrownBy(
            () -> AppDatabaseRoleCallback.validate("app\"; DROP ROLE x; --", "pw", "owner"))
        .hasMessageContaining("must match");
    assertThatThrownBy(() -> AppDatabaseRoleCallback.validate("App", "pw", "owner"))
        .hasMessageContaining("must match");
  }
}
