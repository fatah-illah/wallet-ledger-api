package io.github.fatahillah.walletledger.outbox;

import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Writes one outbox row per completed posting, following the event contract (wallet-risk-service
 * {@code docs/events.md}, v1).
 *
 * <p>Both methods require the caller's transaction ({@link Propagation#MANDATORY}): the row must
 * commit or roll back with the posting it describes, so calling them outside one is a bug and
 * fails.
 *
 * <p>The JSON is built in SQL from the rows the posting has just written, not from request data:
 * the event can't disagree with the ledger, and it can only contain ids, amounts and times. {@code
 * occurredAt} is the journal's {@code created_at}, in UTC with milliseconds and a {@code Z}.
 *
 * <p>Reversals write no event: the v1 contract has no event type for them.
 */
@Component
public class OutboxEvents {

  /** The journal's created_at, truncated to milliseconds: the occurred_at column. */
  private static final String OCCURRED_AT = "date_trunc('milliseconds', j.created_at)";

  /** The same instant as the contract's string, e.g. {@code 2026-12-02T08:15:30.123Z}. */
  private static final String OCCURRED_AT_JSON =
      "to_char(" + OCCURRED_AT + " AT TIME ZONE 'UTC', 'YYYY-MM-DD\"T\"HH24:MI:SS.MS\"Z\"')";

  private static final String INSERT_COLUMNS =
      """
      WITH ev AS (SELECT uuidv7() AS id)
      INSERT INTO outbox_events
          (event_id, event_type, schema_version, wallet_id, value, occurred_at)
      """;

  private static final String TOP_UP_COMPLETED =
      INSERT_COLUMNS
          + """
          SELECT ev.id, 'TopUpCompleted', 1, w.id,
                 jsonb_build_object(
                     'eventId', ev.id,
                     'eventType', 'TopUpCompleted',
                     'schemaVersion', 1,
                     'occurredAt', %s,
                     'walletId', w.id,
                     'payload', jsonb_build_object(
                         'topUpId', j.id,
                         'walletId', w.id,
                         'amount', e.amount,
                         'currency', a.currency::text)),
                 %s
          FROM ev, journal_transactions j
          JOIN ledger_entries e ON e.journal_id = j.id
          JOIN ledger_accounts a ON a.id = e.account_id
          JOIN wallets w ON w.ledger_account_id = e.account_id
          WHERE j.id = :journalId AND j.type = 'TOPUP'\
          """
              .formatted(OCCURRED_AT_JSON, OCCURRED_AT);

  private static final String TRANSFER_COMPLETED =
      INSERT_COLUMNS
          + """
          SELECT ev.id, 'TransferCompleted', 1, t.from_wallet_id,
                 jsonb_build_object(
                     'eventId', ev.id,
                     'eventType', 'TransferCompleted',
                     'schemaVersion', 1,
                     'occurredAt', %s,
                     'walletId', t.from_wallet_id,
                     'payload', jsonb_build_object(
                         'transferId', t.id,
                         'fromWalletId', t.from_wallet_id,
                         'toWalletId', t.to_wallet_id,
                         'amount', t.amount,
                         'currency', w.currency::text)),
                 %s
          FROM ev, transfers t
          JOIN journal_transactions j ON j.id = t.id
          JOIN wallets w ON w.id = t.from_wallet_id
          WHERE t.id = :transferId AND j.type = 'TRANSFER'\
          """
              .formatted(OCCURRED_AT_JSON, OCCURRED_AT);

  private final JdbcClient jdbc;

  OutboxEvents(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  /** TopUpCompleted for a TOPUP journal posted in the current transaction; key = the wallet. */
  @Transactional(propagation = Propagation.MANDATORY)
  public void topUpCompleted(UUID journalId) {
    insertOne(TOP_UP_COMPLETED, "journalId", journalId);
  }

  /** TransferCompleted for a transfer written in the current transaction; key = the sender. */
  @Transactional(propagation = Propagation.MANDATORY)
  public void transferCompleted(UUID transferId) {
    insertOne(TRANSFER_COMPLETED, "transferId", transferId);
  }

  private void insertOne(String sql, String name, UUID id) {
    int rows = jdbc.sql(sql).param(name, id).update();
    if (rows != 1) {
      // Rolls the posting back with it: a posting must never commit without its event.
      throw new IllegalStateException("Expected 1 outbox row for " + id + ", inserted " + rows);
    }
  }
}
