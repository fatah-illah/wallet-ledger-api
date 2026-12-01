package io.github.fatahillah.walletledger.ledger;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.fatahillah.walletledger.support.ApiClient;
import io.github.fatahillah.walletledger.support.IntegrationTest;
import io.github.fatahillah.walletledger.support.OwnerDatabase;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import tools.jackson.databind.JsonNode;

@IntegrationTest
@ExtendWith(OutputCaptureExtension.class)
class ReconciliationEndpointIntegrationTest {

  private static final String RECONCILIATION = "/api/v1/admin/reconciliation";

  @LocalServerPort int port;
  @Autowired OwnerDatabase owner;

  ApiClient api;

  @BeforeEach
  void setUp() {
    api = new ApiClient(port);
  }

  @Test
  void adminGetsABalancedReport() {
    // Some activity first, so the report covers real postings.
    String user = api.registerNewUser("recon-password-1").get("accessToken").asString();
    String wallet = api.post("/api/v1/wallets", "", user).json().get("id").asString();
    api.post("/api/v1/wallets/" + wallet + "/top-ups", "{\"amount\":7000}", user);

    var r = api.get(RECONCILIATION, api.loginAsAdmin());

    assertThat(r.status()).isEqualTo(200);
    JsonNode report = r.json();
    assertThat(report.get("balanced").asBoolean()).isTrue();
    assertThat(report.get("totalBalance").asLong()).isZero();
    assertThat(report.get("unbalancedJournals").asLong()).isZero();
    assertThat(report.get("mismatchedAccounts").isEmpty()).isTrue();
    assertThat(report.get("accountsChecked").asLong()).isGreaterThanOrEqualTo(2);
    assertThat(report.get("journalsChecked").asLong()).isGreaterThanOrEqualTo(1);
    assertThat(report.get("checkedAt").asString()).isNotBlank();
  }

  @Test
  void aDriftedBalanceIsReportedAndLogged(CapturedOutput output) {
    String user = api.registerNewUser("recon-password-2").get("accessToken").asString();
    String wallet = api.post("/api/v1/wallets", "", user).json().get("id").asString();
    UUID account =
        owner
            .jdbc()
            .queryForObject(
                "SELECT ledger_account_id FROM wallets WHERE id = ?::uuid", UUID.class, wallet);

    shiftStoredBalance(account, 5);
    try {
      var r = api.get(RECONCILIATION, api.loginAsAdmin());

      assertThat(r.status()).isEqualTo(200);
      JsonNode report = r.json();
      assertThat(report.get("balanced").asBoolean()).isFalse();
      assertThat(report.get("totalBalance").asLong()).isEqualTo(5);
      JsonNode mismatch = report.get("mismatchedAccounts").get(0);
      assertThat(mismatch.get("accountId").asString()).isEqualTo(account.toString());
      assertThat(mismatch.get("storedBalance").asLong()).isEqualTo(5);
      assertThat(mismatch.get("entriesSum").asLong()).isZero();
      assertThat(output).contains("Ledger reconciliation FAILED: 1 mismatched accounts");
    } finally {
      shiftStoredBalance(account, -5);
    }
    assertThat(api.get(RECONCILIATION, api.loginAsAdmin()).json().get("balanced").asBoolean())
        .isTrue();
  }

  @Test
  void regularUsersAreForbidden() {
    String user = api.registerNewUser("recon-password-3").get("accessToken").asString();

    var r = api.get(RECONCILIATION, user);

    assertThat(r.status()).isEqualTo(403);
    assertThat(r.json().get("code").asString()).isEqualTo("FORBIDDEN");
  }

  @Test
  void anonymousCallersAreUnauthorized() {
    assertThat(api.get(RECONCILIATION, null).status()).isEqualTo(401);
  }

  /** Corruption only the owner role can cause; undone in the same test. */
  private void shiftStoredBalance(UUID accountId, long delta) {
    owner.inTransaction(jdbc -> {
      jdbc.execute("ALTER TABLE ledger_accounts DISABLE TRIGGER ledger_accounts_guard");
      jdbc.update(
          "UPDATE ledger_accounts SET balance = balance + ? WHERE id = ?", delta, accountId);
      jdbc.execute("ALTER TABLE ledger_accounts ENABLE TRIGGER ledger_accounts_guard");
    });
  }
}
