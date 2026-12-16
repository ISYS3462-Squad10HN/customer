package io.roomscanner.customer.commerce.application;

import java.util.UUID;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
@Profile("commerce-demo")
public class CommerceOutbox {
  private final JdbcTemplate jdbc;

  public CommerceOutbox(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  public void enqueue(String kind, UUID aggregateId, String dedupKey, String json) {
    jdbc.update(
        "insert into commerce_outbox(kind, aggregate_id, dedup_key, payload) values(?,?,?,?::jsonb) on conflict(kind,dedup_key) do nothing",
        kind,
        aggregateId,
        dedupKey,
        json);
  }
}
