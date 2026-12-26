package io.roomscanner.customer.commerce.adapters.out.kafka;

import io.roomscanner.customer.commerce.application.PartnerOutcomes;
import io.roomscanner.customer.commerce.application.PartnerOutcomes.Outcome;
import io.roomscanner.customer.commerce.application.PartnerOutcomes.Quote;
import io.roomscanner.customer.commerce.application.PartnerOutcomes.Refusal;
import io.roomscanner.customer.commerce.application.PartnerOutcomes.Result;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.kafka.annotation.KafkaListener;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Checks the PMS message envelope and hands its content to the orders. */
class PmsReplies {
  private final PartnerOutcomes outcomes;
  private final JsonMapper json = new JsonMapper();

  PmsReplies(PartnerOutcomes outcomes) {
    this.outcomes = outcomes;
  }

  private record Details(String reason, String denyReason, UUID orderId, String pmsBookingId) {}

  private record Failure(String code, Boolean retryable, Details details) {}

  private record Envelope(
      UUID correlationId,
      String type,
      Integer version,
      String source,
      String squadCode,
      String status,
      Failure error,
      JsonNode payload) {}

  @KafkaListener(
      topics = {
        PmsExchange.QUOTE_RESPONSE,
        PmsExchange.CREATE_RESPONSE,
        PmsExchange.CANCEL_RESPONSE,
        PmsExchange.OUTCOME
      },
      groupId = "cp-commerce-pms",
      containerFactory = "pmsReplies")
  void receive(ConsumerRecord<String, byte[]> message) {
    switch (message.topic()) {
      case PmsExchange.QUOTE_RESPONSE -> quote(message);
      case PmsExchange.CREATE_RESPONSE -> create(message);
      case PmsExchange.CANCEL_RESPONSE -> cancel(message);
      case PmsExchange.OUTCOME -> outcome(message);
      default -> throw new IllegalArgumentException("Unexpected topic " + message.topic());
    }
  }

  private void quote(ConsumerRecord<String, byte[]> message) {
    var reply = read(message, PmsExchange.QUOTE.responseType);
    if (isOk(reply))
      outcomes.quoted(reply.correlationId(), message.key(), payload(reply, Quote.class));
    else outcomes.quoteRefused(reply.correlationId(), message.key(), refusal(reply.error()));
  }

  private void create(ConsumerRecord<String, byte[]> message) {
    var reply = read(message, PmsExchange.CREATE.responseType);
    if (isOk(reply)) outcomes.created(reply.correlationId(), payload(reply, Result.class));
    else outcomes.createRefused(reply.correlationId(), refusal(reply.error()));
  }

  private void cancel(ConsumerRecord<String, byte[]> message) {
    var reply = read(message, PmsExchange.CANCEL.responseType);
    if (isOk(reply)) outcomes.cancelled(reply.correlationId(), payload(reply, Result.class));
    else outcomes.cancelRefused(reply.correlationId(), refusal(reply.error()));
  }

  private void outcome(ConsumerRecord<String, byte[]> message) {
    var event = read(message, "BookingOutcome");
    var outcome = payload(event, Outcome.class);
    if (!event.correlationId().equals(outcome.outcomeId())) throw unusable();
    outcomes.decided(outcome);
  }

  private Envelope read(ConsumerRecord<String, byte[]> message, String type) {
    if (message.value() == null) throw unusable();
    var envelope = json.readValue(message.value(), Envelope.class);
    if (envelope == null
        || envelope.correlationId() == null
        || !type.equals(envelope.type())
        || !Integer.valueOf(PmsExchange.VERSION).equals(envelope.version())
        || !"PMS".equals(envelope.source())
        || !ProviderMessages.SQUAD.equals(envelope.squadCode())) throw unusable();
    return envelope;
  }

  private static boolean isOk(Envelope reply) {
    if ("OK".equals(reply.status()) && reply.error() == null) return true;
    if ("ERROR".equals(reply.status()) && reply.payload() != null && reply.payload().isNull())
      return false;
    throw unusable();
  }

  private <T> T payload(Envelope envelope, Class<T> type) {
    if (envelope.payload() == null || !envelope.payload().isObject()) throw unusable();
    return json.treeToValue(envelope.payload(), type);
  }

  private static Refusal refusal(Failure error) {
    if (error == null || error.code() == null || error.retryable() == null) throw unusable();
    var details = error.details() == null ? new Details(null, null, null, null) : error.details();
    return new Refusal(
        error.code(),
        error.retryable(),
        details.reason(),
        details.denyReason(),
        details.orderId(),
        details.pmsBookingId());
  }

  private static IllegalArgumentException unusable() {
    return new IllegalArgumentException("The message does not match the PMS agreement");
  }
}
