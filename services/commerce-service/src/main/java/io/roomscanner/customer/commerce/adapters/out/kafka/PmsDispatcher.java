package io.roomscanner.customer.commerce.adapters.out.kafka;

import io.roomscanner.customer.commerce.application.PartnerBookings;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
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
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Sends the stored PMS requests, each at most four times.
 *
 * <p>An attempt waits ten seconds for its answer, then two, four and eight seconds before the next.
 * After the last one a price waits for the customer to ask again. A create or a cancellation waits
 * for the PMS outcome, because silence never proves that nothing was booked.
 */
class PmsDispatcher {
  private static final Logger LOG = LoggerFactory.getLogger(PmsDispatcher.class);
  private static final int MAX_ATTEMPTS = 4;
  private static final int ANSWER_SECONDS = 10;
  private static final int BROKER_RETRY_SECONDS = 2;
  private static final int BATCH = 32;

  /** The fourth attempt of a create that started at the end of its window: 12 + 14 + 18 later. */
  private static final int LAST_RESEND_SECONDS = PartnerBookings.CREATE_WINDOW_SECONDS + 44;

  /**
   * A create has a deadline, so it goes first. Skipping a locked order as well keeps this from
   * deadlocking with the reply listener.
   */
  private static final String NEXT_DUE =
      """
      select c.correlation_id,c.order_id,c.kind,c.payload::text as body,c.attempt,
        c.sent_at is not null as was_tried,c.acknowledged,o.room_id,o.expires_at
      from commerce_partner_command c join commerce_partner_order o on o.id=c.order_id
      where c.state='OPEN' and c.due_at<=now()
        and not (c.kind='CANCEL' and exists (select 1 from commerce_partner_command b
          where b.order_id=c.order_id and b.kind='CREATE' and b.state='OPEN' and not b.acknowledged))
      order by c.kind='CREATE' desc,c.due_at limit 1 for update of c,o skip locked
      """;

  private static final Step NOTHING_TO_SEND = () -> {};

  private final JdbcTemplate jdbc;
  private final TransactionTemplate tx;
  private final KafkaTemplate<String, byte[]> kafka;
  private final JsonMapper json = new JsonMapper();

  PmsDispatcher(JdbcTemplate jdbc, TransactionTemplate tx, KafkaTemplate<String, byte[]> kafka) {
    this.jdbc = jdbc;
    this.tx = tx;
    this.kafka = kafka;
  }

  private record Row(
      UUID correlationId,
      UUID orderId,
      PmsExchange exchange,
      JsonNode payload,
      int attempt,
      boolean wasTried,
      boolean isAcknowledged,
      UUID roomId,
      Instant expiresAt) {
    boolean isCreatePastExpiryBy(int seconds) {
      return exchange == PmsExchange.CREATE
          && !Instant.now().isBefore(expiresAt.plusSeconds(seconds));
    }
  }

  private interface Step {
    void run() throws TimeoutException, InterruptedException;
  }

  @Scheduled(fixedDelay = 400, scheduler = "pmsScheduler")
  void dispatch() {
    try {
      for (int step = 0; step < BATCH; step++) {
        // The attempt is stored before sending, so a crash can delay a message but not lose it.
        var next = tx.execute(ignored -> claimNext());
        if (next == null) return;
        next.run();
      }
    } catch (TimeoutException brokerDown) {
      LOG.warn("{}. It stays queued.", brokerDown.getMessage());
    } catch (InterruptedException stopping) {
      Thread.currentThread().interrupt();
    }
  }

  private Step claimNext() {
    var due =
        jdbc.query(
            NEXT_DUE,
            (row, n) -> {
              var expiresAt = row.getTimestamp("expires_at");
              return new Row(
                  row.getObject("correlation_id", UUID.class),
                  row.getObject("order_id", UUID.class),
                  PmsExchange.valueOf(row.getString("kind")),
                  json.readTree(row.getString("body")),
                  row.getInt("attempt"),
                  row.getBoolean("was_tried"),
                  row.getBoolean("acknowledged"),
                  row.getObject("room_id", UUID.class),
                  expiresAt == null ? null : expiresAt.toInstant());
            });
    if (due.isEmpty()) return null;
    var row = due.getFirst();
    if (!row.isAcknowledged() && row.isCreatePastExpiryBy(PartnerBookings.CREATE_WINDOW_SECONDS))
      return row.wasTried() ? stopSending(row) : abandonCreate(row);
    if (row.attempt() >= MAX_ATTEMPTS || row.isCreatePastExpiryBy(LAST_RESEND_SECONDS))
      return stopSending(row);
    return attempt(row);
  }

  private Step attempt(Row row) {
    int attempt = row.attempt() + 1;
    int pause = attempt < MAX_ATTEMPTS ? 1 << attempt : 0;
    jdbc.update(
        """
        update commerce_partner_command set attempt=?,sent_at=now(),
          due_at=now()+?*interval '1 second' where correlation_id=?
        """,
        attempt,
        ANSWER_SECONDS + pause,
        row.correlationId());
    return () -> {
      try {
        ProviderMessages.send(kafka, message(row, attempt));
        jdbc.update(
            "update commerce_partner_command set acknowledged=true where correlation_id=?",
            row.correlationId());
      } catch (TimeoutException brokerDown) {
        // Only acknowledged messages count, or an outage would use up every attempt.
        jdbc.update(
            """
            update commerce_partner_command set attempt=?,due_at=now()+?*interval '1 second'
            where correlation_id=? and attempt=? and state='OPEN'
            """,
            row.attempt(),
            BROKER_RETRY_SECONDS,
            row.correlationId(),
            attempt);
        throw brokerDown;
      }
    };
  }

  private ProducerRecord<String, byte[]> message(Row row, int attempt) {
    var exchange = row.exchange();
    var envelope = new LinkedHashMap<String, Object>();
    envelope.put("messageId", UUID.randomUUID());
    envelope.put("correlationId", row.correlationId());
    envelope.put("type", exchange.requestType);
    envelope.put("version", PmsExchange.VERSION);
    envelope.put("source", "CP");
    envelope.put("squadCode", ProviderMessages.SQUAD);
    envelope.put("replyTo", exchange.responseTopic);
    envelope.put("attempt", attempt);
    envelope.put("sentAt", Instant.now().truncatedTo(ChronoUnit.MILLIS).toString());
    envelope.put("payload", row.payload());
    var key = exchange == PmsExchange.QUOTE ? row.roomId() : row.orderId();
    return new ProducerRecord<>(
        exchange.requestTopic, key.toString(), json.writeValueAsBytes(envelope));
  }

  private Step stopSending(Row row) {
    LOG.warn("Order {} has no PMS answer to its {}", row.orderId(), row.exchange());
    jdbc.update(
        """
        update commerce_partner_command set state='EXHAUSTED',payload=payload-'customer'
        where correlation_id=?
        """,
        row.correlationId());
    if (row.exchange() == PmsExchange.QUOTE)
      jdbc.update(
          "update commerce_partner_order set status='QUOTE_UNANSWERED' where id=?", row.orderId());
    return NOTHING_TO_SEND;
  }

  /** Nothing was ever sent and the PMS would refuse it now, so no booking can exist. */
  private Step abandonCreate(Row row) {
    LOG.error("Order {} missed the window for its create", row.orderId());
    jdbc.update(
        """
        update commerce_partner_command set state='ANSWERED',payload=payload-'customer'
        where order_id=? and state='OPEN'
        """,
        row.orderId());
    jdbc.update(
        """
        update commerce_partner_order set status='NOT_BOOKED',create_result='FAILED',
          failure_code='CREATE_WINDOW_MISSED',cancellation=null where id=?
        """,
        row.orderId());
    return NOTHING_TO_SEND;
  }
}
