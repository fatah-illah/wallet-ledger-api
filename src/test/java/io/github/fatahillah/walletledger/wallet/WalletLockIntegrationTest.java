package io.github.fatahillah.walletledger.wallet;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import io.github.fatahillah.walletledger.support.ApiClient;
import io.github.fatahillah.walletledger.support.IntegrationTest;
import io.github.fatahillah.walletledger.support.TestcontainersConfiguration;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

/**
 * Proves the lock that serializes a freeze with in-flight money movement, without any test hook in
 * production code. Each "transaction" is a raw connection from the app's own pool (so it runs as
 * the least-privilege app role) with auto-commit off, and the production {@link WalletRepository}
 * is bound to that one connection:
 *
 * <ul>
 *   <li>transaction 1 calls {@link WalletRepository#lockShared}, the exact query top-ups (via
 *       WalletService.lockForPosting) and transfers use, and stays open;
 *   <li>transaction 2 runs the freeze ({@link WalletRepository#updateStatus}) with a 1 s
 *       lock_timeout, and must fail with 55P03 lock_not_available while transaction 1 is open.
 * </ul>
 */
@IntegrationTest
class WalletLockIntegrationTest {

  private static final String LOCK_NOT_AVAILABLE = "55P03";

  @LocalServerPort int port;
  @Autowired DataSource appDataSource;

  UUID walletId;

  @BeforeEach
  void setUp() {
    var api = new ApiClient(port);
    String token = api.registerNewUser("lock-test-password-1").get("accessToken").asString();
    walletId = UUID.fromString(api.post("/api/v1/wallets", "", token).json().get("id").asString());
  }

  @Test
  void freezeWaitsForATopUpsShareLockAndSucceedsOnceItCommits() throws Exception {
    try (Connection tx1 = openTransaction();
        Connection tx2 = openTransaction()) {
      assertThat(currentUser(tx1)).isEqualTo(TestcontainersConfiguration.APP_DB_USER);

      // Transaction 1: what a top-up does before posting. Not committed yet.
      List<Wallet> locked = repositoryOn(tx1).lockShared(List.of(walletId));
      assertThat(locked).singleElement().extracting(Wallet::status).isEqualTo(WalletStatus.ACTIVE);

      // Transaction 2: the freeze, allowed to wait at most 1 s for the row lock.
      setLocalLockTimeout(tx2);
      Throwable blocked =
          catchThrowable(() -> repositoryOn(tx2).updateStatus(walletId, WalletStatus.FROZEN));

      assertThat(blocked).as("freeze must not get past the share lock").isNotNull();
      assertThat(sqlState(blocked)).isEqualTo(LOCK_NOT_AVAILABLE);
      tx2.rollback(); // the failed statement aborted transaction 2

      // Transaction 1 finishes; the same freeze now goes through.
      tx1.commit();
      setLocalLockTimeout(tx2);
      var frozen = repositoryOn(tx2).updateStatus(walletId, WalletStatus.FROZEN);
      tx2.commit();

      assertThat(frozen).get().extracting(Wallet::status).isEqualTo(WalletStatus.FROZEN);
    }
  }

  @Test
  void twoPostingsOnTheSameWalletDoNotBlockEachOther() throws Exception {
    // FOR SHARE, not FOR UPDATE: concurrent top-ups/transfers only serialize on the ledger rows.
    try (Connection tx1 = openTransaction();
        Connection tx2 = openTransaction()) {
      repositoryOn(tx1).lockShared(List.of(walletId));

      setLocalLockTimeout(tx2);
      assertThat(repositoryOn(tx2).lockShared(List.of(walletId))).hasSize(1);

      tx1.rollback();
      tx2.rollback();
    }
  }

  // ---- helpers --------------------------------------------------------------------------------

  /**
   * A pooled app-role connection with auto-commit off. Closing returns it to the pool; HikariCP
   * rolls back anything still open and restores auto-commit, so a failed assertion can't leak a
   * lock or a transaction into other tests.
   */
  private Connection openTransaction() throws SQLException {
    Connection connection = appDataSource.getConnection();
    connection.setAutoCommit(false);
    return connection;
  }

  /** The production repository, bound to exactly this one connection (and its transaction). */
  private static WalletRepository repositoryOn(Connection connection) {
    var single = new SingleConnectionDataSource(connection, true); // true: never closes it
    return new WalletRepository(JdbcClient.create(single));
  }

  private static void setLocalLockTimeout(Connection connection) throws SQLException {
    try (var statement = connection.createStatement()) {
      statement.execute("SET LOCAL lock_timeout = '1s'");
    }
  }

  private static String currentUser(Connection connection) throws SQLException {
    try (var statement = connection.createStatement();
        var rs = statement.executeQuery("SELECT current_user")) {
      rs.next();
      return rs.getString(1);
    }
  }

  private static @Nullable String sqlState(Throwable failure) {
    for (Throwable t = failure; t != null; t = t.getCause()) {
      if (t instanceof SQLException sql) {
        return sql.getSQLState();
      }
    }
    return null;
  }
}
