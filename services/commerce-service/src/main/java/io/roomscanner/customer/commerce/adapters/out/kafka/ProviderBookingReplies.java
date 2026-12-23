package io.roomscanner.customer.commerce.adapters.out.kafka;

import io.roomscanner.customer.commerce.application.OwnerDecisionService;
import io.roomscanner.customer.commerce.application.OwnerDecisionService.Decision;
import io.roomscanner.customer.commerce.application.OwnerDecisionService.PaymentAction;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.annotation.KafkaListener;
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
      String orderId, String decision, Long revision, PaymentDecision paymentDecision) {}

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

  private record Command(long id, String kind, UUID orderId) {}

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
      case ProviderMessages.OUTCOME -> decided(read(message, Outcome.class));
      default -> throw new IllegalArgumentException("Unexpected topic " + message.topic());
    }
  }

  private void created(ConsumerRecord<String, byte[]> message) {
    var command = waiting("correlation_id", message);
    if (command == null) return;
    var reply = read(message, CreateReply.class);
    requireOrder(command, reply.orderId());
    if (!"PENDING_APPROVAL".equals(reply.bookingStatus())
        && !"REJECTED".equals(reply.bookingStatus())) throw unusable();
    apply(
        command.orderId(),
        reply.revision(),
        reply.bookingStatus(),
        reply.bookingId(),
        reply.paymentDecision());
    ProviderBookingDispatcher.complete(jdbc, command.id());
  }

  private void cancelled(ConsumerRecord<String, byte[]> message) {
    var command = waiting("correlation_id", message);
    if (command == null) return;
    var reply = read(message, CancelReply.class);
    requireOrder(command, reply.orderId());
    if (reply.decision() == null) throw unusable();
    switch (reply.decision()) {
      case "REJECTED" -> decisions.cancelRefused(command.orderId());
      case "TERMINAL_REJECTION" ->
          apply(command.orderId(), reply.revision(), "REJECTED", null, reply.paymentDecision());
      case "ACCEPTED", "OUTCOME_UNKNOWN" -> {
        // Neither carries a refund decision. The outcome or the next status check does.
        return;
      }
      default -> throw unusable();
    }
    ProviderBookingDispatcher.complete(jdbc, command.id());
  }

  private void checked(ConsumerRecord<String, byte[]> message) {
    var command = waiting("status_check_id", message);
    if (command == null) return;
    var reply = read(message, StatusReply.class);
    requireOrder(command, reply.orderId());
    if (reply.result() == null) throw unusable();
    switch (reply.result()) {
      case "UNKNOWN" -> {
        // Only a paid create may be repeated after its last resend.
        if (command.kind().equals("BOOKING_CREATE"))
          ProviderBookingDispatcher.resendNow(jdbc, command.id());
      }
      case "TERMINAL_REJECTION" -> {
        apply(command.orderId(), reply.revision(), "REJECTED", null, reply.paymentDecision());
        ProviderBookingDispatcher.complete(jdbc, command.id());
      }
      case "FOUND" -> found(command, reply);
      default -> throw unusable();
    }
  }

  private void found(Command command, StatusReply reply) {
    var reservation = reply.reservation();
    if (reservation == null || reservation.bookingStatus() == null) throw unusable();
    apply(
        command.orderId(),
        reply.revision(),
        reservation.bookingStatus(),
        reservation.bookingId(),
        reply.paymentDecision());
    boolean answersCancel = reservation.bookingStatus().startsWith("CANCELLED_");
    if (command.kind().equals("BOOKING_CREATE") || answersCancel)
      ProviderBookingDispatcher.complete(jdbc, command.id());
  }

  private void decided(Outcome outcome) {
    if (!ProviderMessages.SQUAD.equals(outcome.originSquadId())) return;
    apply(
        orderId(outcome.orderId()),
        outcome.revision(),
        outcome.bookingStatus(),
        outcome.bookingId(),
        outcome.paymentDecision());
  }

  private void apply(
      UUID orderId, Long revision, String status, String bookingId, PaymentDecision payment) {
    if (revision == null || revision < 1 || status == null) throw unusable();
    decisions.apply(orderId, new Decision(revision, status, bookingId, action(status, payment)));
  }

  private static PaymentAction action(String status, PaymentDecision payment) {
    if (payment == null) return null;
    if (!(status.equals("CONFIRMED") ? "RELEASE" : "REFUND").equals(payment.action())
        || payment.paymentActionId() == null
        || payment.paymentActionId().isBlank()
        || payment.amountMinor() == null
        || payment.currency() == null) throw unusable();
    return new PaymentAction(payment.paymentActionId(), payment.amountMinor(), payment.currency());
  }

  /** The unfinished command a reply answers. Other replies are late, repeated or not ours. */
  private Command waiting(String column, ConsumerRecord<String, byte[]> message) {
    var correlationId = ProviderMessages.correlationId(message);
    var commands =
        correlationId == null
            ? java.util.List.<Command>of()
            : jdbc.query(
                """
                select id,kind,payload->>'orderId' as order_id from commerce_outbox o
                where kind in ('BOOKING_CREATE','BOOKING_CANCEL') and %s=?
                  and not exists (select 1 from commerce_inbox i
                    where i.source='local' and i.event_id=o.id::text)
                """
                    .formatted(column),
                (row, n) ->
                    new Command(
                        row.getLong(1), row.getString(2), UUID.fromString(row.getString(3))),
                correlationId);
    if (commands.isEmpty()) {
      LOG.debug("Ignored an unmatched reply on {}", message.topic());
      return null;
    }
    return commands.getFirst();
  }

  private <T> T read(ConsumerRecord<String, byte[]> message, Class<T> type) {
    if (message.value() == null) throw unusable();
    var body = json.readValue(message.value(), type);
    if (body == null) throw unusable();
    return body;
  }

  private static void requireOrder(Command command, String orderId) {
    if (!command.orderId().toString().equals(orderId)) throw unusable();
  }

  private static UUID orderId(String value) {
    if (value == null) throw unusable();
    return UUID.fromString(value);
  }

  private static IllegalArgumentException unusable() {
    return new IllegalArgumentException("The message does not match the agreed contract");
  }
}
