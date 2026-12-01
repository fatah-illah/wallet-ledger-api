package io.github.fatahillah.walletledger.support;

import java.util.function.Consumer;
import javax.sql.DataSource;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * A connection as the database OWNER (the role Flyway migrates with), separate from the app's
 * least-privilege connection. Used to show that the ledger triggers hold even for the owner, and to
 * do things only the owner can (such as simulating corruption).
 */
public final class OwnerDatabase {

  private final PostgreSQLContainer postgres;
  private @Nullable JdbcTemplate jdbc;
  private @Nullable TransactionTemplate transactions;

  OwnerDatabase(PostgreSQLContainer postgres) {
    this.postgres = postgres;
  }

  public String user() {
    return postgres.getUsername();
  }

  public synchronized JdbcTemplate jdbc() {
    if (jdbc == null) {
      // Created on first use: the container's URL is only known once it has started.
      DataSource dataSource =
          new DriverManagerDataSource(
              postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
      jdbc = new JdbcTemplate(dataSource);
      transactions = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
    }
    return jdbc;
  }

  /** Runs {@code work} in one owner transaction, committed at the end. */
  public void inTransaction(Consumer<JdbcTemplate> work) {
    JdbcTemplate template = jdbc();
    TransactionTemplate tx = transactions;
    if (tx == null) {
      throw new IllegalStateException("not initialised");
    }
    tx.executeWithoutResult(status -> work.accept(template));
  }
}
