package io.roomscanner.customer.commerce.adapters.out;

import io.roomscanner.customer.commerce.application.BookingOutcomeService;
import io.roomscanner.customer.commerce.application.FixtureOwnerService;
import io.roomscanner.customer.commerce.application.PartnerFixtureRelay;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Only the local broker carries these event pointers. The partner wire has its own contract. */
@Component
@Profile("commerce-demo")
@ConditionalOnProperty(name = "commerce.relay.enabled", havingValue = "true")
public class CommerceOutboxKafkaAdapter {
  static final String TOPIC = "roomscanner.cp.commerce.local";
  private final JdbcTemplate jdbc;
  private final KafkaTemplate<String, String> kafka;
  private final FixtureOwnerService owner;
  private final BookingOutcomeService outcomes;
  private final PartnerFixtureRelay partner;

  public CommerceOutboxKafkaAdapter(
      JdbcTemplate jdbc,
      KafkaTemplate<String, String> kafka,
      FixtureOwnerService owner,
      BookingOutcomeService outcomes,
      PartnerFixtureRelay partner) {
    this.jdbc = jdbc;
    this.kafka = kafka;
    this.owner = owner;
    this.outcomes = outcomes;
    this.partner = partner;
  }

  @Scheduled(fixedDelay = 400)
  public void publish() throws Exception {
    for (var row :
        jdbc.queryForList(
            """
       select id,aggregate_id from commerce_outbox o
       where (published_at is null or published_at < now()-interval '30 seconds')
         and not exists (select 1 from commerce_inbox i where source='local' and i.event_id=o.id::text)
       order by id limit 32""")) {
      String id = row.get("id").toString();
      kafka.send(TOPIC, row.get("aggregate_id").toString(), id).get(15, TimeUnit.SECONDS);
      jdbc.update("update commerce_outbox set published_at=now() where id=?", row.get("id"));
    }
  }

  @KafkaListener(topics = TOPIC)
  public void receive(String event) {
    if (event == null || !event.matches("[1-9][0-9]{0,17}")) return;
    var rows =
        jdbc.queryForList(
            """
      select kind,aggregate_id,dedup_key,payload::text as body,payload->>'revision' as revision,payload->>'status' as status,
             (payload->>'reservation')::uuid as reservation,(payload->>'actionId')::uuid as action_id
        from commerce_outbox where id=?
        and not exists(select 1 from commerce_inbox where source='local' and event_id=?)""",
            Long.valueOf(event),
            event);
    if (rows.isEmpty()) return;
    var row = rows.getFirst();
    var id = (UUID) row.get("aggregate_id");
    switch ((String) row.get("kind")) {
      case "PMS_QUOTE", "PMS_CREATE", "PMS_CANCEL", "PMS_OUTCOME", "PMS_PAYMENT" -> {
        partner.receive(event, id, (String) row.get("dedup_key"), (String) row.get("body"));
        return; // The fixture commits its own receipt with the reply.
      }
      case "PMS_REPLY" -> {
        partner.receiveReply(event, (String) row.get("dedup_key"), (String) row.get("body"));
        return;
      }
      case "BOOKING_CREATE" -> owner.request(id, false);
      case "BOOKING_CANCEL" -> owner.request(id, true);
      case "FIXTURE_OUTCOME" ->
          outcomes.apply(
              id,
              Long.parseLong((String) row.get("revision")),
              (String) row.get("status"),
              (UUID) row.get("reservation"),
              (UUID) row.get("action_id"));
      default -> {
        /* Notifications and settlement reports stay in the local evidence log. */
      }
    }
    // Handler replay after a crash is safe by order, revision and payment action.
    jdbc.update(
        "insert into commerce_inbox(source,event_id) values ('local',?) on conflict do nothing",
        event);
  }
}
