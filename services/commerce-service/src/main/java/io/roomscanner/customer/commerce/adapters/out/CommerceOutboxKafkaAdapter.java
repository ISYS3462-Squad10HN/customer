package io.roomscanner.customer.commerce.adapters.out;

import io.roomscanner.customer.commerce.application.BookingOutcomeService;
import io.roomscanner.customer.commerce.application.BookingOutcomeService.ReviewStart;
import io.roomscanner.customer.commerce.application.FixtureOwnerService;
import io.roomscanner.customer.commerce.application.PartnerFixtureRelay;
import java.time.LocalDate;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Only the local broker carries these event pointers. ProviderBookingDispatcher owns the partner
 * wire and, once enabled, the three kinds that belong on it.
 */
@Component
@Profile("commerce-demo")
@ConditionalOnProperty(name = "commerce.relay.enabled", havingValue = "true")
public class CommerceOutboxKafkaAdapter {
  static final String TOPIC = "roomscanner.cp.commerce.local";
  private static final Set<String> PROVIDER_KINDS =
      Set.of("BOOKING_CREATE", "BOOKING_CANCEL", "PAYMENT_SETTLEMENT");
  private final JdbcTemplate jdbc;
  private final KafkaTemplate<String, String> kafka;
  private final FixtureOwnerService owner;
  private final BookingOutcomeService outcomes;
  private final PartnerFixtureRelay partner;
  private final boolean providerOnKafka;
  private final boolean noticesOnKafka;

  public CommerceOutboxKafkaAdapter(
      JdbcTemplate jdbc,
      KafkaTemplate<String, String> kafka,
      FixtureOwnerService owner,
      BookingOutcomeService outcomes,
      PartnerFixtureRelay partner,
      @Value("${commerce.provider.kafka.enabled:false}") boolean providerOnKafka,
      @Value("${commerce.notices.enabled:false}") boolean noticesOnKafka) {
    this.jdbc = jdbc;
    this.kafka = kafka;
    this.owner = owner;
    this.outcomes = outcomes;
    this.partner = partner;
    this.providerOnKafka = providerOnKafka;
    this.noticesOnKafka = noticesOnKafka;
  }

  @Scheduled(fixedDelay = 400)
  public void publish() throws Exception {
    for (var row :
        jdbc.queryForList(
            """
       select id,aggregate_id,kind,published_at,dispatch_started_at,
         greatest(published_at,dispatch_started_at) is not null as resend
       from commerce_outbox o
       where (greatest(published_at,dispatch_started_at) is null
         or greatest(published_at,dispatch_started_at) < now()-interval '30 seconds')
         and not exists (select 1 from commerce_inbox i where source='local' and i.event_id=o.id::text)
         and not (? and kind in ('BOOKING_CREATE','BOOKING_CANCEL','PAYMENT_SETTLEMENT'))
         and not (? and kind in ('BOOKING_CONFIRMED','BOOKING_CANCELLED','REFUND_COMPLETED','MEMBERSHIP_EXPIRED'))
       order by id limit 32""",
            providerOnKafka,
            noticesOnKafka)) {
      String id = row.get("id").toString();
      // Claim before sending. An acknowledgement can be lost even if the owner got the command.
      if ("BOOKING_CREATE".equals(row.get("kind"))
          && jdbc.update(
                  """
                  update commerce_outbox o set dispatch_started_at=now()
                  where id=? and published_at is not distinct from ?
                    and dispatch_started_at is not distinct from ?
                    and not exists (select 1 from commerce_inbox i
                      where i.source='local' and i.event_id=o.id::text)
                  """,
                  row.get("id"),
                  row.get("published_at"),
                  row.get("dispatch_started_at"))
              == 0) continue;
      if (Boolean.TRUE.equals(row.get("resend"))
          && "BOOKING_CREATE".equals(row.get("kind"))
          && ownerAlreadyDecided((UUID) row.get("aggregate_id"))) {
        // The decision reaches CP through its own outcome event; resending the create adds nothing.
        jdbc.update(
            "insert into commerce_inbox(source,event_id) values ('local',?) on conflict do nothing",
            id);
        continue;
      }
      kafka.send(TOPIC, row.get("aggregate_id").toString(), id).get(15, TimeUnit.SECONDS);
      jdbc.update("update commerce_outbox set published_at=now() where id=?", row.get("id"));
    }
  }

  /**
   * Check booking status before resending a paid create (API 65f71cf). UNKNOWN or an unreachable
   * status exchange keeps the resend; neither is a refusal, so no money moves.
   */
  private boolean ownerAlreadyDecided(UUID orderId) {
    try {
      var result = owner.status(orderId).result();
      return "FOUND".equals(result) || "TERMINAL_REJECTION".equals(result);
    } catch (RuntimeException unreachable) {
      return false;
    }
  }

  @KafkaListener(topics = TOPIC)
  public void receive(String event) {
    if (event == null || !event.matches("[1-9][0-9]{0,17}")) return;
    var rows =
        jdbc.queryForList(
            """
      select kind,aggregate_id,dedup_key,payload::text as body,payload->>'revision' as revision,payload->>'status' as status,
             (payload->>'reservation')::uuid as reservation,(payload->>'actionId')::uuid as action_id,
             payload->>'reviewEligibleFrom' as review_from
        from commerce_outbox where id=?
        and not exists(select 1 from commerce_inbox where source='local' and event_id=?)""",
            Long.valueOf(event),
            event);
    if (rows.isEmpty()) return;
    var row = rows.getFirst();
    // Published before the partner link was enabled. The Provider Portal answers it instead.
    if (providerOnKafka && PROVIDER_KINDS.contains(row.get("kind"))) return;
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
              (UUID) row.get("action_id"),
              reviewStart((String) row.get("review_from")));
      default -> {
        /* Notifications and settlement reports stay in the local evidence log. */
      }
    }
    // Handler replay after a crash is safe by order, revision and payment action.
    jdbc.update(
        "insert into commerce_inbox(source,event_id) values ('local',?) on conflict do nothing",
        event);
  }

  private static ReviewStart reviewStart(String date) {
    return new ReviewStart(date == null ? null : LocalDate.parse(date));
  }
}
