package io.roomscanner.customer.discovery.fixtures;

import io.roomscanner.customer.discovery.fixtures.FixturePmsBooking.CancelRequest;
import io.roomscanner.customer.discovery.fixtures.FixturePmsBooking.CreateRequest;
import io.roomscanner.customer.discovery.fixtures.FixturePmsBooking.Event;
import io.roomscanner.customer.discovery.fixtures.FixturePmsBooking.PriceRefusal;
import io.roomscanner.customer.discovery.fixtures.FixturePmsBooking.QuoteRequest;
import io.roomscanner.customer.discovery.fixtures.FixturePmsBooking.Refund;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;

/**
 * Answers the price, booking and cancellation requests of PMS Parts 2 and 4 and sends the outcomes.
 * Nothing is stored, because reading the request topics again gives the same orders. Not
 * thread-safe.
 */
final class FixturePmsBookings implements FixtureBookingPartner {
  private static final Logger LOG = LoggerFactory.getLogger(FixturePmsBookings.class);
  static final String ROOM_ID = FixturePmsBooking.LOTUS_ROOM;
  private static final String QUOTE = "pms.booking.quote.request";
  private static final String CREATE = "pms.booking.create.request";
  private static final String CANCEL = "pms.booking.cancel.request";
  private static final String OUTCOME = "pms.booking.outcome";

  private record Types(String request, String response) {}

  private static final Map<String, Types> TYPES =
      Map.of(
          QUOTE, new Types("QuoteRequest", "Quote"),
          CREATE, new Types("BookingRequest", "BookingResult"),
          CANCEL, new Types("CancellationRequest", "CancellationResult"));

  /** After Commerce has asked a second time. */
  private static final Duration LATE = Duration.ofSeconds(15);

  /** Longer than the hotel takes to decide, so its confirmation arrives before the reply. */
  private static final Duration AFTER_THE_DECISION = Duration.ofSeconds(25);

  // Testing volumes only: every order from the topics' seven days stays in memory.
  private final Map<String, FixturePmsBooking> orders = new HashMap<>();

  @Override
  public String[] requestTopics() {
    return TYPES.keySet().toArray(String[]::new);
  }

  @Override
  public List<String> replyTopics() {
    return List.of(
        FixturePmsMessages.responseTopic(QUOTE),
        FixturePmsMessages.responseTopic(CREATE),
        FixturePmsMessages.responseTopic(CANCEL),
        OUTCOME);
  }

  @Override
  public ProducerRecord<String, byte[]> answer(ConsumerRecord<String, byte[]> request) {
    var envelope = FixturePmsMessages.read(request);
    var types = TYPES.get(request.topic());
    var responseTopic = FixturePmsMessages.responseTopic(request.topic());
    var content =
        FixturePmsMessages.isRequest(envelope, types.request(), responseTopic)
            ? content(request, envelope)
            : null;
    if (content == null) {
      LOG.warn("Ignored a message on {} that is not a PMS contract request", request.topic());
      return null;
    }
    var reply =
        FixturePmsMessages.envelope(types.response(), envelope.path("correlationId").asString());
    reply.putAll(content);
    return message(responseTopic, request.key(), reply);
  }

  /** The status with a payload or an error. Null for an unusable request. */
  private Map<String, Object> content(ConsumerRecord<String, byte[]> request, JsonNode envelope) {
    var payload = envelope.path("payload");
    var at = Instant.ofEpochMilli(request.timestamp());
    try {
      return switch (request.topic()) {
        case QUOTE ->
            quote(read(payload, QuoteRequest.class), envelope.path("attempt").asInt(1), at);
        case CREATE -> create(read(payload, CreateRequest.class), at);
        default -> cancel(read(payload, CancelRequest.class), at);
      };
    } catch (JacksonException | ArithmeticException unusable) {
      return null;
    }
  }

  private static <T> T read(JsonNode payload, Class<T> type) {
    return payload.isObject() ? FixturePmsMessages.JSON.treeToValue(payload, type) : null;
  }

  private FixturePmsBooking order(String orderId) {
    return orders.computeIfAbsent(orderId, FixturePmsBooking::new);
  }

  private Map<String, Object> quote(QuoteRequest request, int attempt, Instant at) {
    if (request == null || !request.isUsable()) return null;
    var booking = order(request.orderId());
    var refusal = booking.quote(request, attempt, at);
    if (refusal != null) return refusedPrice(refusal);
    var stay = booking.stay();
    var owner = booking.listing().hotel().city().owner();
    var total = FixturePms.money(booking.total());
    var price = new LinkedHashMap<String, Object>();
    price.put("quoteId", booking.quoteId());
    price.put("pmsBookingId", booking.pmsBookingId());
    price.put("roomId", stay.roomId());
    price.put("squadCode", owner);
    price.put("checkIn", stay.checkIn());
    price.put("checkOut", stay.checkOut());
    price.put("nights", stay.nights());
    price.put("quantity", stay.quantity());
    price.put("pricePerNight", FixturePms.money(booking.listing().room().price()));
    price.put("subtotal", total);
    price.put("discount", null);
    price.put("total", total);
    price.put("expiresAt", booking.expiresAt());
    price.put("payment", Map.of("mode", "OWNER_COLLECTED"));
    price.put("paymentSessionId", booking.paymentSessionId());
    // Match the owner's contract host, but use a fixture-only token. No payment page or
    // processor session is created; this address is for simulated replies, not navigation.
    var token = "TEST-" + booking.paymentSessionId();
    price.put(
        "paymentUrl",
        switch (owner) {
          case "SQUAD-4" -> "https://checkout.stripe.com/c/pay/" + token;
          case "SQUAD-9" -> "https://www.sandbox.paypal.com/checkoutnow?token=" + token;
          default -> throw new IllegalStateException("Unknown fixture payment owner");
        });
    price.put(
        "cancellationPolicy",
        "Free cancellation before the check-in day. No cancellation from that day on.");
    return ok(price);
  }

  private static Map<String, Object> refusedPrice(PriceRefusal refusal) {
    var error = FixturePmsMessages.error(refusal.code(), refusal.isRetryable());
    if (refusal.reason() != null) error.put("details", Map.of("reason", refusal.reason()));
    return error(error);
  }

  private Map<String, Object> create(CreateRequest request, Instant at) {
    if (request == null || request.orderId() == null) return null;
    var booking = order(request.orderId());
    if (!booking.hasPrice()) return refused(booking, request.orderId(), "QUOTE_NOT_FOUND", null);
    // Part 4, section 4: a wrong binding refuses this request only and changes no order.
    if (!booking.isBound(request))
      return refused(booking, request.orderId(), "QUOTE_MISMATCH", null);
    booking.create(request, at);
    if (booking.isCreateUnknown()) return ok(result(booking, request.orderId(), "OUTCOME_UNKNOWN"));
    var refusal = booking.createRefusal();
    if (refusal != null) return refused(booking, request.orderId(), refusal, null);
    var result = result(booking, request.orderId(), "CREATED");
    result.put("booking", booking(booking, request.orderId(), null));
    return ok(result);
  }

  private Map<String, Object> cancel(CancelRequest request, Instant at) {
    if (request == null || request.orderId() == null) return null;
    var orderId = request.orderId();
    var booking = order(orderId);
    if (!booking.hasPrice()) return refused(booking, orderId, "BOOKING_NOT_FOUND", null);
    booking.cancel(request, at);
    var choice = booking.choice();
    var refusal = booking.cancelRefusal();
    if (choice == FixturePmsCase.CANCEL_UNKNOWN_THEN_DONE
        || choice == FixturePmsCase.CANCEL_UNKNOWN_THEN_REFUSED) {
      var unknown = result(booking, orderId, "OUTCOME_UNKNOWN");
      unknown.put("funds", funds(booking, null));
      return ok(unknown);
    }
    if (refusal != null) return refused(booking, orderId, refusal, booking.denyReason());
    var cancellation = booking.cancellation();
    var funds = fundsWithVersion(booking, cancellation.refund());
    var result = result(booking, orderId, "CANCELLED");
    if (cancellation.hasBooking()) result.put("booking", booking(booking, orderId, cancellation));
    result.put("funds", funds);
    return ok(result);
  }

  private static Map<String, Object> ok(Map<String, Object> payload) {
    return Map.of("status", "OK", "payload", payload);
  }

  private static Map<String, Object> error(Map<String, Object> error) {
    var content = new LinkedHashMap<String, Object>();
    content.put("status", "ERROR");
    content.put("error", error);
    content.put("payload", null);
    return content;
  }

  private static Map<String, Object> refused(
      FixturePmsBooking booking, String orderId, String code, String denyReason) {
    var details = new LinkedHashMap<String, Object>();
    details.put("orderId", orderId);
    details.put("pmsBookingId", booking.pmsBookingId());
    if (denyReason != null) details.put("denyReason", denyReason);
    var error = FixturePmsMessages.error(code, false);
    error.put("details", details);
    return error(error);
  }

  private static Map<String, Object> result(
      FixturePmsBooking booking, String orderId, String result) {
    var payload = new LinkedHashMap<String, Object>();
    payload.put("result", result);
    payload.put("orderId", orderId);
    payload.put("pmsBookingId", booking.pmsBookingId());
    payload.put("booking", null);
    return payload;
  }

  /** The hotel's booking. The cancellation is null while it stands. */
  private static Map<String, Object> booking(
      FixturePmsBooking booking, String orderId, Event cancellation) {
    var stay = booking.stay();
    var listing = booking.listing();
    var body = new LinkedHashMap<String, Object>();
    body.put("bookingId", booking.bookingId());
    body.put("orderId", orderId);
    body.put("status", cancellation == null ? "PENDING_APPROVAL" : "CANCELLED");
    body.put(
        "provider", Map.of("providerId", listing.providerId(), "name", listing.hotel().name()));
    body.put("branch", FixturePms.branch(listing.hotel()));
    body.put("roomId", listing.roomId());
    body.put("roomName", listing.room().name());
    body.put("checkIn", stay.checkIn());
    body.put("checkOut", stay.checkOut());
    body.put("quantity", stay.quantity());
    body.put("adults", stay.guests().adults());
    body.put("children", stay.guests().children());
    body.put("total", FixturePms.money(booking.total()));
    body.put("discount", null);
    body.put("cancelledBy", cancellation == null ? null : cancellation.cancelledBy());
    body.put("cancellationReason", cancellation == null ? null : reason(booking, cancellation));
    body.put("paymentReference", null);
    body.put(
        "funds", fundsWithVersion(booking, cancellation == null ? null : cancellation.refund()));
    body.put("createdAt", booking.bookedAt());
    body.put("updatedAt", cancellation == null ? booking.bookedAt() : cancellation.at());
    body.put("squadCode", booking.listing().hotel().city().owner());
    return body;
  }

  private static String reason(FixturePmsBooking booking, Event cancellation) {
    return "CUSTOMER".equals(cancellation.cancelledBy())
        ? booking.cancellationReason()
        : "The test hotel cancelled this stay.";
  }

  private static Map<String, Object> funds(FixturePmsBooking booking, Refund refund) {
    var funds = new LinkedHashMap<String, Object>();
    funds.put("movement", refund == null ? "NONE" : "OWNER_REFUND");
    funds.put("status", refund == null ? "NOT_APPLICABLE" : refund.status());
    funds.put("amount", refund == null ? null : FixturePms.money(booking.total()));
    funds.put("reference", null);
    funds.put("failureReason", refund == null ? null : refund.failureReason());
    return funds;
  }

  /** Answers carry the version inside the funds. Outcomes carry it beside them. */
  private static Map<String, Object> fundsWithVersion(FixturePmsBooking booking, Refund refund) {
    var funds = funds(booking, refund);
    if (refund != null) funds.put("version", refund.version());
    return funds;
  }

  @Override
  public List<Duration> sendAfter(ConsumerRecord<String, byte[]> request) {
    var orderId = FixturePmsMessages.read(request).at("/payload/orderId").asString("");
    var booking = orders.get(orderId);
    if (booking == null) return List.of();
    var isTopicOf =
        Map.of(
            FixturePmsCase.NO_PRICE, QUOTE,
            FixturePmsCase.LATE_PRICE, QUOTE,
            FixturePmsCase.RESULT_LOST, CREATE,
            FixturePmsCase.RESULT_UNKNOWN_THEN_TOO_LATE, CREATE,
            FixturePmsCase.RESULT_AFTER_CONFIRMATION, CREATE,
            FixturePmsCase.CANCEL_LOST, CANCEL);
    var choice = booking.choice();
    if (request.topic().equals(isTopicOf.get(choice)))
      return switch (choice) {
        case LATE_PRICE -> List.of(LATE);
        case RESULT_AFTER_CONFIRMATION -> List.of(AFTER_THE_DECISION);
        default -> List.of();
      };
    return Collections.nCopies(copies(booking), Duration.ZERO);
  }

  private static int copies(FixturePmsBooking booking) {
    return booking.choice() == FixturePmsCase.SENT_TWICE ? 2 : 1;
  }

  @Override
  public List<ProducerRecord<String, byte[]>> due(Instant now) {
    var messages = new ArrayList<ProducerRecord<String, byte[]>>();
    orders.forEach(
        (orderId, booking) ->
            booking.unsent(now).stream()
                .map(event -> outcome(orderId, booking, event))
                .forEach(
                    message -> messages.addAll(Collections.nCopies(copies(booking), message))));
    return messages;
  }

  private static ProducerRecord<String, byte[]> outcome(
      String orderId, FixturePmsBooking booking, Event event) {
    var type = event.type();
    boolean isCreated = type.equals(FixturePmsBooking.CREATE_RESOLVED) && event.code() == null;
    boolean isCancelled = type.equals(FixturePmsBooking.CANCELLED);
    var payload = new LinkedHashMap<String, Object>();
    payload.put("outcomeId", event.id(orderId));
    payload.put("type", type);
    payload.put("orderId", orderId);
    payload.put("pmsBookingId", booking.pmsBookingId());
    payload.put("squadCode", booking.listing().hotel().city().owner());
    payload.put("bookingId", event.hasBooking() ? booking.bookingId() : null);
    payload.put("status", status(event));
    payload.put(
        "result",
        type.equals(FixturePmsBooking.CREATE_RESOLVED) ? (isCreated ? "CREATED" : "FAILED") : null);
    payload.put("failureCode", event.code());
    payload.put(
        "denyReason",
        type.equals(FixturePmsBooking.CANCELLATION_REFUSED) ? booking.denyReason() : null);
    payload.put("booking", isCreated ? booking(booking, orderId, null) : null);
    payload.put("cancelledBy", event.cancelledBy());
    payload.put("reason", isCancelled ? reason(booking, event) : null);
    payload.put("funds", funds(booking, event.refund()));
    payload.put("version", event.refund() == null ? null : event.refund().version());
    payload.put("occurredAt", event.at());
    var envelope = FixturePmsMessages.envelope("BookingOutcome", event.id(orderId));
    envelope.put("payload", payload);
    return message(OUTCOME, orderId, envelope);
  }

  private static String status(Event event) {
    return switch (event.type()) {
      case FixturePmsBooking.CREATE_RESOLVED -> event.code() == null ? "PENDING_APPROVAL" : null;
      case FixturePmsBooking.CONFIRMED -> "CONFIRMED";
      case FixturePmsBooking.CANCELLED -> "CANCELLED";
      default -> null;
    };
  }

  private static ProducerRecord<String, byte[]> message(
      String topic, String key, Map<String, Object> body) {
    return new ProducerRecord<>(topic, key, FixturePmsMessages.JSON.writeValueAsBytes(body));
  }
}
