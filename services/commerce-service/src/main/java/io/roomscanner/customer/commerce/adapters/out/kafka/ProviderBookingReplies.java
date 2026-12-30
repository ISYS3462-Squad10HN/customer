package io.roomscanner.customer.commerce.adapters.out.kafka;

import static java.nio.charset.StandardCharsets.UTF_8;

import io.roomscanner.customer.commerce.application.BookingOutcomeService.ReviewStart;
import io.roomscanner.customer.commerce.application.OwnerDecisionService;
import io.roomscanner.customer.commerce.application.OwnerDecisionService.Decision;
import io.roomscanner.customer.commerce.application.OwnerDecisionService.PaymentAction;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.Set;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.annotation.KafkaListener;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Receives the Provider Portal's booking replies and decisions.
 *
 * <p>Repeated and late messages are safe: a finished command ignores its replies, and an order only
 * accepts a newer revision. An unusable message is thrown to the error handler, which keeps it in a
 * dead-letter topic.
 */
class ProviderBookingReplies {
  private static final Logger LOG = LoggerFactory.getLogger(ProviderBookingReplies.class);
  private final JdbcTemplate jdbc;
  private final OwnerDecisionService decisions;
  private final JsonMapper json = new JsonMapper();

  ProviderBookingReplies(JdbcTemplate jdbc, OwnerDecisionService decisions) {
    this.jdbc = jdbc;
    this.decisions = decisions;
  }

  private record PaymentDecision(
      String action, String paymentActionId, Long amountMinor, String currency) {}

  private record CreateReply(
      String orderId,
      String bookingId,
      String bookingStatus,
      Long revision,
      PaymentDecision paymentDecision) {}

  private record CancelReply(
      String orderId,
      String bookingId,
      String decision,
      Long revision,
      PaymentDecision paymentDecision) {}

  private record Reservation(String bookingId, String bookingStatus) {}

  private record StatusReply(
      String orderId,
      String result,
      Long revision,
      Reservation reservation,
      PaymentDecision paymentDecision) {}

  private record Outcome(
      String originSquadId,
      String orderId,
      String bookingId,
      Long revision,
      String bookingStatus,
      PaymentDecision paymentDecision) {}

  private record Command(long id, String kind, UUID orderId, String bookingId) {}

  @KafkaListener(
      topics = {
        ProviderMessages.CREATE_REPLY,
        ProviderMessages.CANCEL_REPLY,
        ProviderMessages.STATUS_REPLY,
        ProviderMessages.OUTCOME
      },
      groupId = "cp-commerce",
      containerFactory = "providerDecisions")
  void receive(ConsumerRecord<String, byte[]> message) {
    switch (message.topic()) {
      case ProviderMessages.CREATE_REPLY -> created(message);
      case ProviderMessages.CANCEL_REPLY -> cancelled(message);
      case ProviderMessages.STATUS_REPLY -> checked(message);
      case ProviderMessages.OUTCOME -> decided(message);
      default -> throw new IllegalArgumentException("Unexpected topic " + message.topic());
    }
  }

  private void created(ConsumerRecord<String, byte[]> message) {
    var command = waiting("correlation_id", "BOOKING_CREATE", message);
    if (command == null) return;
    var body = body(message);
    requireOrder(command, body, message);
    requireBookingField(body);
    requireRevision(body);
    if (!body.path("bookingStatus").isString()) throw unusable();
    var reply = json.treeToValue(body, CreateReply.class);
    if (!"PENDING_APPROVAL".equals(reply.bookingStatus())
        && !"REJECTED".equals(reply.bookingStatus())) throw unusable();
    if ("REJECTED".equals(reply.bookingStatus())) {
      if (reply.bookingId() != null
          || !body.path("error").isObject()
          || !body.path("error").path("errorCode").isString()
          || !body.path("error").path("message").isString()) throw unusable();
      requirePayment(body);
    } else {
      requireId(reply.bookingId());
      forbid(body, "paymentDecision");
    }
    apply(
        command.orderId(),
        reply.revision(),
        reply.bookingStatus(),
        reply.bookingId(),
        reply.paymentDecision(),
        reviewStart(command.orderId(), body));
    ProviderBookingDispatcher.complete(jdbc, command.id());
  }

  private void cancelled(ConsumerRecord<String, byte[]> message) {
    var command = waiting("correlation_id", "BOOKING_CANCEL", message);
    if (command == null) return;
    var body = body(message);
    requireOrder(command, body, message);
    requireBookingField(body);
    if (!body.path("decision").isString()) throw unusable();
    var reply = json.treeToValue(body, CancelReply.class);
    if (reply.decision() == null) throw unusable();
    if (!"TERMINAL_REJECTION".equals(reply.decision()))
      forbid(body, "revision", "rejectionCode", "paymentDecision");
    switch (reply.decision()) {
      case "REJECTED" -> {
        // Only the refusal to this cancellation and the known booking may restore it.
        if (!java.util.Objects.equals(command.bookingId(), reply.bookingId())) throw unusable();
        decisions.cancelRefused(command.orderId(), command.id());
        return;
      }
      case "TERMINAL_REJECTION" -> {
        if (reply.bookingId() != null
            || command.bookingId() != null
            || !"ERR_CANCELLED_BEFORE_CREATE".equals(body.path("rejectionCode").asString()))
          throw unusable();
        forbid(body, "bookingStatus", "error");
        requireRevision(body);
        requirePayment(body);
        apply(command.orderId(), reply.revision(), "REJECTED", null, reply.paymentDecision());
      }
      case "ACCEPTED" -> {
        requireId(reply.bookingId());
        if (command.bookingId() != null && !command.bookingId().equals(reply.bookingId()))
          throw unusable();
        if (!"CANCELLED_BY_CUSTOMER".equals(body.path("bookingStatus").asString()))
          throw unusable();
        // ACCEPTED carries no refund authority; only an outcome or status does.
        return;
      }
      case "OUTCOME_UNKNOWN" -> {
        forbid(body, "bookingStatus");
        if (reply.bookingId() != null
            && command.bookingId() != null
            && !command.bookingId().equals(reply.bookingId())) throw unusable();
        return;
      }
      default -> throw unusable();
    }
    completeIfResolved(command);
  }

  private void checked(ConsumerRecord<String, byte[]> message) {
    var command = waiting("status_check_id", null, message);
    if (command == null) return;
    var body = body(message);
    requireOrder(command, body, message);
    if (!body.path("result").isString()) throw unusable();
    var reply = json.treeToValue(body, StatusReply.class);
    if (reply.result() == null) throw unusable();
    switch (reply.result()) {
      case "UNKNOWN" -> {
        // The durable schedule already owns the bounded retry or reconciliation. No new
        // authority comes from UNKNOWN, including when the normal send budget is exhausted.
        forbid(body, "revision", "reservation", "paymentDecision");
      }
      case "TERMINAL_REJECTION" -> {
        requireRevision(body);
        requirePayment(body);
        if (!body.path("rejectionCode").isString()
            || body.path("rejectionCode").asString().isBlank()) throw unusable();
        forbid(body, "reservation");
        apply(command.orderId(), reply.revision(), "REJECTED", null, reply.paymentDecision());
        completeIfResolved(command);
      }
      case "FOUND" -> {
        requireRevision(body);
        var reservation = body.path("reservation");
        if (!reservation.isObject()
            || !reservation.path("bookingId").isString()
            || !reservation.path("bookingStatus").isString()) throw unusable();
        if (body.has("paymentDecision")) requirePayment(body);
        found(command, reply);
      }
      default -> throw unusable();
    }
  }

  private void found(Command command, StatusReply reply) {
    var reservation = reply.reservation();
    if (reservation == null
        || reservation.bookingStatus() == null
        || !Set.of(
                "PENDING_APPROVAL", "CONFIRMED", "CANCELLED_BY_CUSTOMER", "CANCELLED_BY_PROVIDER")
            .contains(reservation.bookingStatus())) throw unusable();
    requireId(reservation.bookingId());
    if ("PENDING_APPROVAL".equals(reservation.bookingStatus()) && reply.paymentDecision() != null)
      throw unusable();
    // A newer active status may update the known booking but is not a cancellation verdict.
    apply(
        command.orderId(),
        reply.revision(),
        reservation.bookingStatus(),
        reservation.bookingId(),
        reply.paymentDecision());
    boolean answersCancel = reservation.bookingStatus().startsWith("CANCELLED_");
    if (command.kind().equals("BOOKING_CREATE") || answersCancel) completeIfResolved(command);
  }

  private void completeIfResolved(Command command) {
    if (command.kind().equals("BOOKING_CANCEL")) {
      // A terminal-looking reply with an old revision may have been ignored by the booking
      // state machine. Do not consume the pending cancellation in that case.
      var status =
          jdbc.queryForObject(
              "select b.status from commerce_booking b join commerce_outbox o on o.aggregate_id=b.id where o.id=?",
              String.class,
              command.id());
      if ("CANCELLATION_REQUESTED".equals(status)) return;
    }
    ProviderBookingDispatcher.complete(jdbc, command.id());
  }

  private void decided(ConsumerRecord<String, byte[]> message) {
    var body = body(message);
    if (!body.path("originSquadId").isString() || body.path("originSquadId").asString().isBlank())
      throw unusable();
    var outcome = json.treeToValue(body, Outcome.class);
    if (!ProviderMessages.SQUAD.equals(outcome.originSquadId())) return;
    requireOrder(null, body, message);
    var event = orderId(header(message, "eventId"));
    parseInstant(header(message, "occurredAt"));
    requireBookingField(body);
    requireRevision(body);
    if (!body.path("decidedAt").isString()) throw unusable();
    parseInstant(body.path("decidedAt").asString());
    if (outcome.bookingStatus() == null
        || !Set.of("CONFIRMED", "REJECTED", "CANCELLED_BY_PROVIDER", "CANCELLED_BY_CUSTOMER")
            .contains(outcome.bookingStatus())) throw unusable();
    if ("REJECTED".equals(outcome.bookingStatus())) {
      if (outcome.bookingId() != null) throw unusable();
      requirePayment(body);
    } else {
      requireId(outcome.bookingId());
      if ("CONFIRMED".equals(outcome.bookingStatus()) || body.has("paymentDecision"))
        requirePayment(body);
    }
    decisions.applyOutcome(
        orderId(outcome.orderId()),
        new Decision(
            outcome.revision(),
            outcome.bookingStatus(),
            outcome.bookingId(),
            action(outcome.bookingStatus(), outcome.paymentDecision()),
            reviewStart(orderId(outcome.orderId()), body)),
        event);
  }

  private void apply(
      UUID orderId, Long revision, String status, String bookingId, PaymentDecision payment) {
    apply(orderId, revision, status, bookingId, payment, null);
  }

  private void apply(
      UUID orderId,
      Long revision,
      String status,
      String bookingId,
      PaymentDecision payment,
      ReviewStart reviewStart) {
    if (revision == null || revision < 1 || status == null) throw unusable();
    decisions.apply(
        orderId, new Decision(revision, status, bookingId, action(status, payment), reviewStart));
  }

  /** A bad review date must not hold up the booking or its money, so it only blocks reviews. */
  private static ReviewStart reviewStart(UUID orderId, JsonNode body) {
    var date = body.path("reviewEligibleFrom");
    if (date.isMissingNode() || date.isNull()) return new ReviewStart(null);
    // The agreed form has 10 characters. A longer year parses too, but PostgreSQL cannot store it.
    boolean agreedForm = date.isString() && date.asString().length() == 10;
    try {
      return new ReviewStart(LocalDate.parse(agreedForm ? date.asString() : ""));
    } catch (DateTimeParseException unreadable) {
      LOG.warn("The hotel sent an unreadable first review date, order {}", orderId);
      return new ReviewStart(null);
    }
  }

  private static PaymentAction action(String status, PaymentDecision payment) {
    if (payment == null) return null;
    if (!(status.equals("CONFIRMED") ? "RELEASE" : "REFUND").equals(payment.action())
        || payment.paymentActionId() == null
        || payment.paymentActionId().isBlank()
        || payment.paymentActionId().length() > 64
        || payment.amountMinor() == null
        || payment.amountMinor() < 0
        || payment.currency() == null
        || !payment.currency().matches("[A-Z]{3}")) throw unusable();
    return new PaymentAction(payment.paymentActionId(), payment.amountMinor(), payment.currency());
  }

  /** The unfinished command a reply answers. Other replies are late, repeated or not ours. */
  private Command waiting(String column, String kind, ConsumerRecord<String, byte[]> message) {
    var correlationId = ProviderMessages.correlationId(message);
    if (correlationId == null) throw unusable();
    var commands =
        jdbc.query(
            """
                select o.id,o.kind,o.payload->>'orderId' as order_id,
                  coalesce(r.reference,b.provider_booking_id::text) as booking_id
                from commerce_outbox o
                left join commerce_booking b on b.id=o.aggregate_id
                left join commerce_owner_reference r on r.id=b.provider_booking_id
                where o.kind in ('BOOKING_CREATE','BOOKING_CANCEL') and o.%s=?
                  and o.provider_sends>0 and not exists (select 1 from commerce_inbox i
                    where i.source='local' and i.event_id=o.id::text)
                """
                .formatted(column),
            (row, n) ->
                new Command(
                    row.getLong(1),
                    row.getString(2),
                    UUID.fromString(row.getString(3)),
                    row.getString(4)),
            correlationId);
    if (commands.isEmpty()) {
      LOG.debug("Ignored an unmatched reply on {}", message.topic());
      return null;
    }
    if (commands.size() != 1) throw unusable();
    var command = commands.getFirst();
    if (kind != null && !kind.equals(command.kind())) throw unusable();
    return command;
  }

  private JsonNode body(ConsumerRecord<String, byte[]> message) {
    if (message.value() == null) throw unusable();
    var body = json.readTree(message.value());
    if (body == null || !body.isObject()) throw unusable();
    return body;
  }

  private static void requireOrder(
      Command command, JsonNode body, ConsumerRecord<String, byte[]> message) {
    if (!body.path("orderId").isString()) throw unusable();
    var orderId = body.path("orderId").asString();
    if (!orderId(orderId).toString().equals(orderId)
        || !orderId.equals(message.key())
        || (command != null && !command.orderId().toString().equals(orderId))) throw unusable();
  }

  private static void requireBookingField(JsonNode body) {
    if (!body.has("bookingId")) throw unusable();
    if (!body.path("bookingId").isNull()) {
      if (!body.path("bookingId").isString()) throw unusable();
      requireId(body.path("bookingId").asString());
    }
  }

  private static void requireId(String id) {
    if (id == null || id.isBlank() || id.length() > 64) throw unusable();
  }

  private static void requireRevision(JsonNode body) {
    if (!body.path("revision").isIntegralNumber() || body.path("revision").asLong() < 1)
      throw unusable();
  }

  private static void requirePayment(JsonNode body) {
    var payment = body.path("paymentDecision");
    if (!payment.isObject()
        || !payment.path("action").isString()
        || !payment.path("paymentActionId").isString()
        || !payment.path("amountMinor").isIntegralNumber()
        || !payment.path("currency").isString()) throw unusable();
  }

  private static void forbid(JsonNode body, String... fields) {
    for (var field : fields) if (body.has(field)) throw unusable();
  }

  private static String header(ConsumerRecord<String, byte[]> message, String name) {
    var headers = message.headers().headers(name).iterator();
    if (!headers.hasNext()) throw unusable();
    var header = headers.next().value();
    if (header == null || headers.hasNext()) throw unusable();
    return new String(header, UTF_8);
  }

  private static void parseInstant(String value) {
    try {
      Instant.parse(value);
    } catch (java.time.format.DateTimeParseException invalid) {
      throw unusable();
    }
  }

  private static UUID orderId(String value) {
    if (value == null) throw unusable();
    return UUID.fromString(value);
  }

  private static IllegalArgumentException unusable() {
    return new IllegalArgumentException("The message does not match the agreed contract");
  }
}
