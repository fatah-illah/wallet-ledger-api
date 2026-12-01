package io.github.fatahillah.walletledger.common.db;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.regex.Pattern;
import org.flywaydb.core.api.callback.Callback;
import org.flywaydb.core.api.callback.Context;
import org.flywaydb.core.api.callback.Event;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * After every Flyway migrate (so on every startup), lets the least-privilege app role log in with
 * the password from the environment. V4__app_role.sql creates the role and its grants; the password
 * is set here because secrets never live in migrations. Re-running it also applies a changed
 * password.
 *
 * <p>Runs on Flyway's own connection, i.e. as the owner role. Fails fast, without printing any
 * value, if the app password is missing or the app would connect as the owner.
 */
@Component
class AppDatabaseRoleCallback implements Callback {

  private static final Pattern ROLE_NAME = Pattern.compile("[a-z_][a-z0-9_]{0,62}");

  private final String appUser;
  private final String appPassword;

  AppDatabaseRoleCallback(
      @Value("${spring.datasource.username:}") String appUser,
      @Value("${spring.datasource.password:}") String appPassword,
      @Value("${spring.flyway.user:}") String ownerUser) {
    validate(appUser, appPassword, ownerUser);
    this.appUser = appUser;
    this.appPassword = appPassword;
  }

  static void validate(String appUser, String appPassword, String ownerUser) {
    if (!ROLE_NAME.matcher(appUser).matches()) {
      throw new IllegalArgumentException(
          "POSTGRES_APP_USER (spring.datasource.username) must match " + ROLE_NAME.pattern());
    }
    if (ownerUser.isBlank() || ownerUser.equals(appUser)) {
      throw new IllegalArgumentException(
          "The app must not connect as the owner role: set POSTGRES_USER (spring.flyway.user) and"
              + " a different POSTGRES_APP_USER (spring.datasource.username)");
    }
    if (appPassword.isBlank()) {
      throw new IllegalArgumentException(
          "POSTGRES_APP_PASSWORD (spring.datasource.password) must be set");
    }
  }

  @Override
  public boolean supports(Event event, Context context) {
    return event == Event.AFTER_MIGRATE;
  }

  @Override
  public boolean canHandleInTransaction(Event event, Context context) {
    return true;
  }

  @Override
  public void handle(Event event, Context context) {
    Connection connection = context.getConnection();
    try {
      // ALTER ROLE takes no bind parameters, so PostgreSQL itself quotes the name (%I) and the
      // password (%L) from bind values: no string concatenation, no injection.
      String alterRole;
      try (var build =
          connection.prepareStatement(
              "SELECT format('ALTER ROLE %I WITH LOGIN PASSWORD %L', ?, ?)")) {
        build.setString(1, appUser);
        build.setString(2, appPassword);
        try (var rs = build.executeQuery()) {
          rs.next();
          alterRole = rs.getString(1);
        }
      }
      try (var statement = connection.createStatement()) {
        statement.execute(alterRole);
      }
    } catch (SQLException e) {
      // The SQL text contains the password, so neither it nor the driver message is passed on.
      throw new IllegalStateException(
          "Could not set the password of app role %s (SQLState %s)"
              .formatted(appUser, e.getSQLState()));
    }
  }

  @Override
  public String getCallbackName() {
    return "appDatabaseRole";
  }
}
