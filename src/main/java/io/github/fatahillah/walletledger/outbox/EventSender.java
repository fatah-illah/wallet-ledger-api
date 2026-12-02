package io.github.fatahillah.walletledger.outbox;

import java.util.List;

/**
 * Sends a batch of outbox messages to the broker, in list order.
 *
 * <p>Returns only once the broker has acknowledged every message. Throws if any message is not
 * acknowledged; some of the others may then already be on the topic, which is allowed (delivery is
 * at least once, and consumers dedupe by eventId).
 */
public interface EventSender {

  void sendAll(List<OutboxMessage> messages);
}
