package io.roomscanner.customer.commerce.adapters.out.kafka;

import static java.nio.charset.StandardCharsets.UTF_8;

import java.util.LinkedHashMap;
import java.util.UUID;
import java.util.concurrent.TimeoutException;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/**
 * Sends each customer notice from the outbox until the broker has it. The same notice always
 * carries the same intent ID, so the Notification Service shows a repeat only once.
 */
class CustomerNoticeDispatcher {
  private static final Logger LOG = LoggerFactory.getLogger(CustomerNoticeDispatcher.class);
  static final String TOPIC = "roomscanner.cp.commerce.notice";
  private static final int BATCH = 32;

  /**
   * The oldest notice, and whether it is still true. A confirmation waits while a cancellation is
   * undecided, and {@link #STILL_CONFIRMED} checks it again.
   */
  private static final String NEXT =
      """
      select o.id,o.kind,o.dedup_key,b.id as booking_id,coalesce(b.customer_id,o.aggregate_id) as recipient,
        case o.kind
          when 'MEMBERSHIP_EXPIRED' then not exists (select 1 from commerce_payment p
            where p.customer_id=o.aggregate_id and p.purpose='PREMIUM' and p.status='CAPTURED'
              and p.expired_at is null and p.valid_until>now())
          else true end as current
      from commerce_outbox o
      left join commerce_booking b on b.id=o.aggregate_id and o.kind<>'MEMBERSHIP_EXPIRED'
      where o.published_at is null
        and (o.kind='MEMBERSHIP_EXPIRED'
          or o.kind in ('BOOKING_CONFIRMED','BOOKING_CANCELLED','REFUND_COMPLETED') and b.id is not null)
        and not (o.kind='BOOKING_CONFIRMED' and b.status='CANCELLATION_REQUESTED')
      order by o.id limit 1
      """;

  /**
   * Holds the booking until the broker has the confirmation, so a cancellation is accepted either
   * before this check or after the send. The send limit keeps that wait to about two seconds.
   */
  private static final String STILL_CONFIRMED =
      "select status from commerce_booking where id=? for share";

  /** One instance sends at a time, which keeps the order. */
  private static final String TURN =
      "select pg_try_advisory_xact_lock(hashtextextended('customer-notices',0))";

  private final JdbcTemplate jdbc;
  private final TransactionTemplate tx;
  private final KafkaTemplate<String, byte[]> kafka;
  private final JsonMapper json = new JsonMapper();

  CustomerNoticeDispatcher(
      JdbcTemplate jdbc, TransactionTemplate tx, KafkaTemplate<String, byte[]> kafka) {
    this.jdbc = jdbc;
    this.tx = tx;
    this.kafka = kafka;
  }

  private record Notice(
      long id, String kind, String dedupKey, UUID booking, UUID recipient, boolean current) {
    /** Stable across resends and restarts. */
    UUID intentId() {
      return UUID.nameUUIDFromBytes((kind + ":" + dedupKey).getBytes(UTF_8));
    }
  }

  @Scheduled(fixedDelay = 1000, scheduler = "noticeScheduler")
  public void publish() {
    for (int handled = 0; handled < BATCH; handled++)
      if (!Boolean.TRUE.equals(tx.execute(ignored -> publishNext()))) return;
  }

  /** Returns false when nothing is due, another instance is sending or the broker is down. */
  private boolean publishNext() {
    if (!Boolean.TRUE.equals(jdbc.queryForObject(TURN, Boolean.class))) return false;
    var due =
        jdbc.query(
            NEXT,
            (row, n) ->
                new Notice(
                    row.getLong("id"),
                    row.getString("kind"),
                    row.getString("dedup_key"),
                    row.getObject("booking_id", UUID.class),
                    row.getObject("recipient", UUID.class),
                    row.getBoolean("current")));
    if (due.isEmpty()) return false;
    var notice = due.getFirst();
    boolean current = notice.current();
    if (notice.kind().equals("BOOKING_CONFIRMED")) {
      var status = jdbc.queryForObject(STILL_CONFIRMED, String.class, notice.booking());
      if (status.equals("CANCELLATION_REQUESTED")) return true; // Stays queued until decided.
      current = status.equals("CONFIRMED");
    }
    if (current && !send(notice)) return false;
    jdbc.update("update commerce_outbox set published_at=now() where id=?", notice.id());
    return true;
  }

  private boolean send(Notice notice) {
    var body = new LinkedHashMap<String, Object>();
    body.put("version", 1);
    body.put("intentId", notice.intentId());
    body.put("recipient", notice.recipient());
    body.put("kind", notice.kind());
    if (notice.booking() != null) body.put("bookingId", notice.booking());
    try {
      ProviderMessages.send(
          kafka,
          new ProducerRecord<>(TOPIC, notice.recipient().toString(), json.writeValueAsBytes(body)));
      return true;
    } catch (TimeoutException brokerDown) {
      LOG.warn("{}. The notice stays queued.", brokerDown.getMessage());
    } catch (InterruptedException stopping) {
      Thread.currentThread().interrupt();
    }
    return false;
  }
}
