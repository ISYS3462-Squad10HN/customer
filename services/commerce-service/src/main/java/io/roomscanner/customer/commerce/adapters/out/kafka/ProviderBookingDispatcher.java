package io.roomscanner.customer.commerce.adapters.out.kafka;

import static java.nio.charset.StandardCharsets.UTF_8;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeoutException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/**
 * Sends booking commands and settlement reports from the outbox until each has a final answer.
 *
 * <p>An unanswered command alternates between a status check and a resend of the same message.
 * After three resends only a slow status check remains, and only a paid create is repeated, when
 * the Provider Portal answers that it does not know the order. Silence never cancels or refunds
 * anything.
 */
class ProviderBookingDispatcher {
  private static final Logger LOG = LoggerFactory.getLogger(ProviderBookingDispatcher.class);
  static final int MAX_SENDS = 4;
  private static final int BATCH = 32;
  private static final Duration COMMAND_DEADLINE = Duration.ofSeconds(10);
  private static final Duration QUERY_DEADLINE = Duration.ofSeconds(2);
  private static final Duration RECONCILE_EVERY = Duration.ofMinutes(5);
  private static final Duration EVENT_RETRY = Duration.ofSeconds(30);

  /** A receipt in the shared outbox evidence: whichever transport finished a row, it stays done. */
  private static final String NOT_DONE =
      "not exists (select 1 from commerce_inbox i where i.source='local' and i.event_id=%s.id::text)";

  private static final String NEXT_DUE =
      """
      select id,kind,payload::text as body,payload->>'orderId' as order_id,correlation_id,created_at,
        provider_sends,provider_check_next
      from commerce_outbox o
      where kind in ('BOOKING_CREATE','BOOKING_CANCEL','PAYMENT_SETTLEMENT')
        and (provider_due_at is null or provider_due_at<=now()) and %s
        and not (kind='BOOKING_CANCEL' and exists (
          select 1 from commerce_outbox c where c.kind='BOOKING_CREATE'
            and c.aggregate_id=o.aggregate_id and c.provider_sends<? and %s))
      order by provider_due_at nulls first,id limit 1 for update of o skip locked
      """
          .formatted(NOT_DONE.formatted("o"), NOT_DONE.formatted("c"));

  private final JdbcTemplate jdbc;
  private final TransactionTemplate tx;
  private final ProviderMessages messages;
  private final JsonMapper json = new JsonMapper();

  ProviderBookingDispatcher(JdbcTemplate jdbc, TransactionTemplate tx, ProviderMessages messages) {
    this.jdbc = jdbc;
    this.tx = tx;
    this.messages = messages;
  }

  private record Row(
      long id,
      String kind,
      byte[] body,
      String orderId,
      UUID correlationId,
      Instant createdAt,
      int sends,
      boolean checkNext) {}

  private interface Message {
    void send() throws TimeoutException, InterruptedException;
  }

  @Scheduled(fixedDelay = 400)
  void dispatch() {
    try {
      for (int sent = 0; sent < BATCH; sent++) {
        // The next step is stored before sending, so a crash can delay a message but not lose it.
        var message = tx.execute(ignored -> claimNext());
        if (message == null) return;
        message.send();
      }
    } catch (TimeoutException brokerDown) {
      LOG.warn("{}. It stays queued.", brokerDown.getMessage());
    } catch (InterruptedException stopping) {
      Thread.currentThread().interrupt();
    }
  }

  private Message claimNext() {
    var due =
        jdbc.query(
            NEXT_DUE,
            (row, n) ->
                new Row(
                    row.getLong("id"),
                    row.getString("kind"),
                    row.getString("body").getBytes(UTF_8),
                    row.getString("order_id"),
                    row.getObject("correlation_id", UUID.class),
                    row.getTimestamp("created_at").toInstant(),
                    row.getInt("provider_sends"),
                    row.getBoolean("provider_check_next")),
            MAX_SENDS);
    if (due.isEmpty()) return null;
    var row = due.getFirst();
    if (row.kind().equals("PAYMENT_SETTLEMENT")) return settlement(row);
    return row.checkNext() ? statusCheck(row) : command(row);
  }

  private Message settlement(Row row) {
    schedule(row, null, false, EVENT_RETRY);
    return () -> {
      messages.event(
          ProviderMessages.SETTLEMENT,
          row.orderId(),
          row.correlationId(),
          row.createdAt(),
          row.body());
      complete(jdbc, row.id());
    };
  }

  private Message command(Row row) {
    var body = row.kind().equals("BOOKING_CANCEL") ? cancelBody(row) : row.body();
    int sends = row.sends() + 1;
    jdbc.update("update commerce_outbox set provider_sends=? where id=?", sends, row.id());
    if (sends < MAX_SENDS) schedule(row, null, true, COMMAND_DEADLINE.plus(backoff(sends)));
    else if (sends == MAX_SENDS) scheduleFirstReconciliation(row);
    else schedule(row, null, true, RECONCILE_EVERY);
    var exchange =
        row.kind().equals("BOOKING_CREATE") ? ProviderMessages.CREATE : ProviderMessages.CANCEL;
    return () -> {
      try {
        messages.request(exchange, row.orderId(), row.correlationId(), row.createdAt(), body);
      } catch (TimeoutException brokerDown) {
        // Only acknowledged messages count as sent, or an outage would use up every resend.
        jdbc.update(
            "update commerce_outbox set provider_sends=? where id=?", row.sends(), row.id());
        schedule(row, null, true, COMMAND_DEADLINE);
        throw brokerDown;
      }
    };
  }

  /**
   * A cancellation held for the create may have been written before the booking had an ID. It is
   * filled in before the first send only, so every resend stays the same message.
   */
  private byte[] cancelBody(Row row) {
    return jdbc
        .queryForList(
            """
            update commerce_outbox o set payload=jsonb_set(o.payload,'{bookingId}',to_jsonb(coalesce(
              (select r.reference from commerce_owner_reference r where r.id=b.provider_booking_id),
              b.provider_booking_id::text)))
            from commerce_booking b where o.id=? and o.provider_due_at is null
              and b.id=o.aggregate_id and b.provider_booking_id is not null
            returning o.payload::text
            """,
            String.class,
            row.id())
        .stream()
        .findFirst()
        .map(body -> body.getBytes(UTF_8))
        .orElse(row.body());
  }

  private Message statusCheck(Row row) {
    var checkId = UUID.randomUUID();
    boolean exhausted = row.sends() >= MAX_SENDS;
    schedule(row, checkId, exhausted, exhausted ? RECONCILE_EVERY : QUERY_DEADLINE);
    if (exhausted) LOG.warn("Order {} still has no Provider answer", row.orderId());
    var body = json.writeValueAsBytes(new StatusRequest(ProviderMessages.SQUAD, row.orderId()));
    return () ->
        messages.request(ProviderMessages.STATUS, row.orderId(), checkId, Instant.now(), body);
  }

  private record StatusRequest(String originSquadId, String orderId) {}

  private void schedule(Row row, UUID statusCheck, boolean checkNext, Duration delay) {
    jdbc.update(
        """
        update commerce_outbox set status_check_id=?,provider_check_next=?,
          provider_due_at=now()+?*interval '1 millisecond' where id=?
        """,
        statusCheck,
        checkNext,
        delay.toMillis(),
        row.id());
  }

  /** The contract waits until five minutes after the later of capture and quote expiry. */
  private void scheduleFirstReconciliation(Row row) {
    jdbc.update(
        """
        update commerce_outbox o set status_check_id=null,provider_check_next=true,
          provider_due_at=greatest(now()+?*interval '1 millisecond',(
            select greatest(p.captured_at,q.expires_at)+?*interval '1 millisecond'
            from commerce_booking b join commerce_quote q on q.id=b.quote_id
            join commerce_payment p on p.id=b.payment_id where b.id=o.aggregate_id))
        where id=?
        """,
        COMMAND_DEADLINE.toMillis(),
        RECONCILE_EVERY.toMillis(),
        row.id());
  }

  private static Duration backoff(int sends) {
    long base = 1000L << (sends - 1);
    return Duration.ofMillis(base + ThreadLocalRandom.current().nextLong(base));
  }

  static void complete(JdbcTemplate jdbc, long outboxId) {
    jdbc.update(
        "insert into commerce_inbox(source,event_id) values ('local',?) on conflict do nothing",
        Long.toString(outboxId));
  }

  static void resendNow(JdbcTemplate jdbc, long outboxId) {
    jdbc.update(
        """
        update commerce_outbox set provider_check_next=false,provider_due_at=now() where id=?
        """,
        outboxId);
  }
}
