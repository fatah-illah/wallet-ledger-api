package io.github.fatahillah.walletledger.outbox;

import java.util.UUID;

/**
 * One outbox row as it goes to Kafka.
 *
 * @param key the source wallet id (the row's wallet_id), the Kafka key
 * @param value the stored JSON (envelope plus payload), the Kafka value
 */
public record OutboxMessage(UUID eventId, String key, String value) {}
