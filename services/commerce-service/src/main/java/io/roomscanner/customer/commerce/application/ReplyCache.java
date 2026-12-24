package io.roomscanner.customer.commerce.application;

import java.time.Duration;
import java.util.Optional;

/**
 * Short-lived cache of correlated Kafka replies (C4, Commerce Redis). It only speeds up the wait
 * for a reply: the outbox in Postgres stays authoritative, so a miss or an outage is never an
 * error.
 */
public interface ReplyCache {
  Duration TTL = Duration.ofSeconds(120);

  void put(String correlation, String payload);

  Optional<String> find(String correlation);
}
