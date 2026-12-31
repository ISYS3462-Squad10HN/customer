package io.roomscanner.customer.commerce.adapters.out.kafka;

import io.roomscanner.customer.commerce.application.BookingCheckoutService;
import java.time.LocalDate;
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
 * Tells the Reviews Service the newest state the hotel gave each booking. Payment is not part of
 * it.
 */
class ReviewEvidenceDispatcher {
  private static final Logger LOG = LoggerFactory.getLogger(ReviewEvidenceDispatcher.class);
  static final String TOPIC = "roomscanner.cp.commerce.booking";
  private static final int BATCH = 32;

  /**
   * An undecided cancellation keeps the state it had before. A confirmation known only from a
   * status reply waits for the hotel's own message, which says whether there is a review date. The
   * row stays locked while it is sent, so two instances cannot send one booking out of order. A
   * crash in the middle of a send can still leave an older state behind a newer one, so run
   * db/operations/resend-review-evidence.sql before Reviews is rebuilt from the topic.
   */
  private static final String NEXT =
      """
      select id,customer_id,provider_id,revision,city_code,
        case when review_eligible_from=check_in then check_in end as eligible_from,
        case status when 'CANCELLATION_REQUESTED' then before_cancel else status end as state
      from commerce_booking
      where revision>evidence_revision
        and case status when 'CANCELLATION_REQUESTED' then before_cancel else status end
          in ('PENDING_APPROVAL','CONFIRMED','REJECTED','CANCELLED_BY_CUSTOMER','CANCELLED_BY_PROVIDER')
        and not (case status when 'CANCELLATION_REQUESTED' then before_cancel else status end='CONFIRMED'
          and review_eligible_from is distinct from check_in and review_start_revision is distinct from revision)
      order by id limit 1 for update skip locked
      """;

  private final JdbcTemplate jdbc;
  private final TransactionTemplate tx;
  private final KafkaTemplate<String, byte[]> kafka;
  private final JsonMapper json = new JsonMapper();

  ReviewEvidenceDispatcher(
      JdbcTemplate jdbc, TransactionTemplate tx, KafkaTemplate<String, byte[]> kafka) {
    this.jdbc = jdbc;
    this.tx = tx;
    this.kafka = kafka;
  }

  private record Evidence(
      UUID booking,
      UUID customer,
      UUID provider,
      long revision,
      String state,
      LocalDate eligibleFrom,
      String cityCode) {}

  @Scheduled(fixedDelay = 1000, scheduler = "evidenceScheduler")
  public void publish() {
    for (int handled = 0; handled < BATCH; handled++)
      if (!Boolean.TRUE.equals(tx.execute(ignored -> publishNext()))) return;
  }

  /** Returns false when nothing is due or the broker is down. */
  private boolean publishNext() {
    var due =
        jdbc.query(
            NEXT,
            (row, n) ->
                new Evidence(
                    row.getObject("id", UUID.class),
                    row.getObject("customer_id", UUID.class),
                    row.getObject("provider_id", UUID.class),
                    row.getLong("revision"),
                    row.getString("state"),
                    row.getObject("eligible_from", LocalDate.class),
                    row.getString("city_code")));
    if (due.isEmpty() || !send(due.getFirst())) return false;
    jdbc.update(
        "update commerce_booking set evidence_revision=? where id=?",
        due.getFirst().revision(),
        due.getFirst().booking());
    return true;
  }

  private boolean send(Evidence evidence) {
    var body = new LinkedHashMap<String, Object>();
    body.put("version", 1);
    body.put("orderId", evidence.booking());
    body.put("customerId", evidence.customer());
    body.put("providerId", evidence.provider());
    body.put("appliedRevision", evidence.revision());
    body.put("reservationStatus", evidence.state());
    // Without a date or a zone Reviews treats the stay as unavailable. Nothing here is a guess.
    if (evidence.eligibleFrom() != null)
      body.put("eligibleFrom", evidence.eligibleFrom().toString());
    BookingCheckoutService.marketZone(evidence.cityCode())
        .ifPresent(zone -> body.put("propertyTimeZone", zone.getId()));
    try {
      ProviderMessages.send(
          kafka,
          new ProducerRecord<>(TOPIC, evidence.booking().toString(), json.writeValueAsBytes(body)));
      return true;
    } catch (TimeoutException brokerDown) {
      LOG.warn("{}. The booking state stays queued for Reviews.", brokerDown.getMessage());
    } catch (InterruptedException stopping) {
      Thread.currentThread().interrupt();
    }
    return false;
  }
}
