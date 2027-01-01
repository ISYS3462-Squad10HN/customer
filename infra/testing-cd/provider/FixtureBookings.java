package io.roomscanner.customer.discovery.fixtures;

import static java.nio.charset.StandardCharsets.UTF_8;

import io.roomscanner.customer.discovery.fixtures.FixtureBooking.Cancel;
import io.roomscanner.customer.discovery.fixtures.FixtureBooking.Create;
import io.roomscanner.customer.discovery.fixtures.FixtureBooking.Decision;
import io.roomscanner.customer.discovery.fixtures.FixtureQuote.Terms;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.TopicPartition;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * Answers the published CP–PP booking messages for the synthetic hotels.
 *
 * <p>Restore durable closures before rebuilding the other decisions from retained requests.
 */
final class FixtureBookings implements FixtureBookingPartner {
  private static final Logger LOG = LoggerFactory.getLogger(FixtureBookings.class);
  private static final JsonMapper JSON = new JsonMapper();
  private static final String ORIGIN = "SQUAD-10";
  static final String CLOSURES = "roomscanner.testing.pp.closures";
  private static final String QUOTE = "booking-quote";
  private static final String CREATE = "booking-create";
  private static final String STATUS = "booking-status";
  private static final String CANCEL = "booking-cancel";
  private static final String SETTLEMENT_TOPIC = "rs.cp.pp.payment-settlement";
  private static final String OUTCOME_TOPIC = "rs.pp.cp.booking-outcome";
  static final List<String> REQUEST_TOPICS =
      List.of(
          requestTopic(QUOTE),
          requestTopic(CREATE),
          requestTopic(STATUS),
          requestTopic(CANCEL),
          SETTLEMENT_TOPIC);
  static final List<String> REPLY_TOPICS =
      List.of(
          replyTopic(QUOTE),
          replyTopic(CREATE),
          replyTopic(STATUS),
          replyTopic(CANCEL),
          OUTCOME_TOPIC);

  /** CP asks for the status or waits for the outcome to recover these. */
  private static final Set<String> LOSABLE = Set.of(requestTopic(CREATE), requestTopic(CANCEL));

  /** Longer than CP waits for a price, so it must ignore the reply. */
  private static final Duration TOO_LATE = Duration.ofSeconds(10);

  /** Longer than the hotel takes to decide, so the outcome reaches CP before these replies. */
  private static final Duration AFTER_THE_DECISION = Duration.ofSeconds(25);

  /** Longer than CP waits for a status before it sends the command again. */
  private static final Duration LATE_STATUS = Duration.ofSeconds(5);

  private record StatusRequest(String originSquadId, String orderId) {}

  /** CP's report of what happened to the money after a decision. */
  record Settlement(
      String orderId,
      String paymentActionId,
      String action,
      Integer settlementRevision,
      Result releaseResult,
      Result customerRefund) {
    record Result(String status) {}

    private Result result() {
      return "RELEASE".equals(action) ? releaseResult : customerRefund;
    }

    private boolean isUsable() {
      return orderId != null
          && paymentActionId != null
          && settlementRevision != null
          && result() != null;
    }

    /** Pending, failed or unknown money is not settled. */
    boolean isSettled() {
      return "SUCCEEDED".equals(result().status());
    }
  }

  // Testing volumes only: every order from the topics' seven days stays in memory.
  // Only the Customer Portal squad is served. Reject every other origin before lookup.
  private final Map<String, FixtureBooking> orders = new HashMap<>();
  private final Map<String, Settlement> settlements = new HashMap<>();
  private List<Long> firstUsdOffsets = List.of();
  private final FixtureQuoteCutover.Session cutoverSession;
  private final boolean mayInitialize;
  private boolean legacyUntilCutover;

  FixtureBookings() {
    this(new FixtureQuoteCutover.Session(), false);
  }

  FixtureBookings(FixtureQuoteCutover.Session cutoverSession, boolean mayInitialize) {
    this.cutoverSession = cutoverSession;
    this.mayInitialize = mayInitialize;
    this.legacyUntilCutover = !mayInitialize;
  }

  @Override
  public void restore(
      List<ConsumerRecord<String, byte[]>> history,
      Map<TopicPartition, Long> ends,
      java.util.function.Consumer<ProducerRecord<String, byte[]>> persist) {
    var cutover = cutoverSession.select(history, ends, mayInitialize);
    firstUsdOffsets = cutover.firstUsd();
    legacyUntilCutover = !mayInitialize && !cutover.recorded();
    restore(history);
    // Synchronous Kafka acknowledgement before this instance can answer or emit a money decision.
    if (mayInitialize && !cutover.recorded()) persist.accept(cutover.marker());
  }

  @Override
  public void checkRecoveryRecord(ConsumerRecord<String, byte[]> record) {
    if (FixtureQuoteCutover.isMarker(record)
        && (legacyUntilCutover
            || !java.util.Arrays.equals(
                record.value(), new FixtureQuoteCutover(firstUsdOffsets, true).marker().value()))) {
      throw new IllegalStateException("Conflicting fixture currency marker; stop before answering");
    }
    if (FixtureQuoteCutover.isMarker(record)) cutoverSession.observed();
  }

  /** The newest report about one payment decision, or null. */
  Settlement settlement(String paymentActionId) {
    return settlements.get(paymentActionId);
  }

  private static String requestTopic(String exchange) {
    return "rs.cp.pp." + exchange + ".request";
  }

  private static String replyTopic(String exchange) {
    return "rs.pp.cp." + exchange + ".reply";
  }

  @Override
  public String[] requestTopics() {
    return Stream.concat(REQUEST_TOPICS.stream(), Stream.of(CLOSURES)).toArray(String[]::new);
  }

  @Override
  public List<String> replyTopics() {
    return REPLY_TOPICS;
  }

  @Override
  public void restore(List<ConsumerRecord<String, byte[]>> history) {
    // A cancellation with an existing booking must see its create even if the
    // cancellation partition was read first.
    for (var record : history)
      if (record.topic().equals(CLOSURES) && !FixtureQuoteCutover.isMarker(record))
        remember(record);
    for (var record : history)
      if (!record.topic().equals(CLOSURES) && !record.topic().equals(requestTopic(CANCEL)))
        remember(record);
    for (var record : history) if (record.topic().equals(requestTopic(CANCEL))) remember(record);
    orders.values().forEach(FixtureBooking::verifyRestoredCurrency);
  }

  private void remember(ConsumerRecord<String, byte[]> request) {
    if (request.topic().equals(CLOSURES)) {
      var cancel = read(request, Cancel.class);
      if (cancel == null
          || !cancel.isUsable()
          || !ORIGIN.equals(cancel.originSquadId())
          || cancel.bookingId() != null
          || !cancel.orderId().equals(request.key()))
        throw new IllegalStateException("Invalid persisted cancellation");
      order(cancel.orderId()).cancel(cancel, Instant.ofEpochMilli(request.timestamp()));
      return;
    }
    handle(request);
  }

  /** Returns null for a message without an answer, so CP takes its own timeout path. */
  @Override
  public ProducerRecord<String, byte[]> answer(ConsumerRecord<String, byte[]> request) {
    return answer(request, ignored -> {});
  }

  @Override
  public ProducerRecord<String, byte[]> answer(
      ConsumerRecord<String, byte[]> request,
      java.util.function.Consumer<ProducerRecord<String, byte[]>> persist) {
    if (request.topic().equals(SETTLEMENT_TOPIC)) {
      settle(request);
      return null;
    }
    var body = handle(request);
    if (body == null) {
      LOG.warn("Ignored a request on {} that does not match the contract", request.topic());
      return null;
    }
    if ("TERMINAL_REJECTION".equals(body.get("decision"))) {
      // Acknowledge the closure before exposing the refund.
      String orderId = (String) body.get("orderId");
      var closed = orders.get(orderId).closure();
      persist.accept(
          new ProducerRecord<>(
              CLOSURES, null, closed.at().toEpochMilli(), orderId, request.value()));
    }
    var reply =
        new ProducerRecord<>(
            replyTopicFor(request), (String) body.get("orderId"), JSON.writeValueAsBytes(body));
    reply.headers().add("correlationId", request.headers().lastHeader("correlationId").value());
    return reply;
  }

  @Override
  public List<Duration> sendAfter(ConsumerRecord<String, byte[]> request) {
    var booking = orders.get(request.key());
    if (booking == null) return List.of(Duration.ZERO);
    if (booking.quotesLate() && request.topic().equals(requestTopic(QUOTE)))
      return List.of(TOO_LATE);
    if (booking.losesReplies() && LOSABLE.contains(request.topic())) return List.of();
    if (booking.repliesSlowly() && LOSABLE.contains(request.topic()))
      return List.of(AFTER_THE_DECISION);
    if (booking.repliesSlowly() && request.topic().equals(requestTopic(STATUS)))
      return List.of(LATE_STATUS);
    return Collections.nCopies(booking.repeatsMessages() ? 2 : 1, Duration.ZERO);
  }

  @Override
  public List<ProducerRecord<String, byte[]>> due(Instant now) {
    var messages = new ArrayList<ProducerRecord<String, byte[]>>();
    orders.forEach(
        (orderId, booking) ->
            booking.unsentOutcomes(now).stream()
                .map(decision -> outcome(orderId, booking, decision))
                .forEach(
                    message ->
                        messages.addAll(
                            Collections.nCopies(booking.repeatsMessages() ? 2 : 1, message))));
    return messages;
  }

  private static String replyTopicFor(ConsumerRecord<String, byte[]> request) {
    return replyTopic(request.topic().replace("rs.cp.pp.", "").replace(".request", ""));
  }

  private static boolean hasReplyHeaders(ConsumerRecord<String, byte[]> request) {
    var correlation = request.headers().lastHeader("correlationId");
    var replyTo = request.headers().lastHeader("replyTo");
    return correlation != null
        && correlation.value() != null
        && replyTo != null
        && replyTo.value() != null
        && replyTopicFor(request).equals(new String(replyTo.value(), UTF_8));
  }

  /** Live requests and history go through here, so a restart never accepts an ignored request. */
  private Map<String, Object> handle(ConsumerRecord<String, byte[]> request) {
    var at = Instant.ofEpochMilli(request.timestamp());
    var topic = request.topic();
    if (topic.equals(SETTLEMENT_TOPIC)) {
      settle(request);
      return null;
    }
    if (!hasReplyHeaders(request)) return null;
    if (topic.equals(requestTopic(QUOTE)))
      return quote(
          read(request, FixtureQuote.Request.class),
          at,
          legacyUntilCutover
              || (!firstUsdOffsets.isEmpty()
                  && request.offset() < firstUsdOffsets.get(request.partition())));
    if (topic.equals(requestTopic(CREATE))) return create(read(request, Create.class), at);
    if (topic.equals(requestTopic(CANCEL))) return cancel(read(request, Cancel.class), at);
    return status(read(request, StatusRequest.class), at);
  }

  /** Only a newer revision counts. A report never changes a booking or sends anything. */
  private void settle(ConsumerRecord<String, byte[]> request) {
    var report = read(request, Settlement.class);
    if (report == null || !report.isUsable()) {
      LOG.warn("Ignored a settlement report that does not match the contract");
      return;
    }
    var known = settlements.get(report.paymentActionId());
    if (known != null && known.settlementRevision() >= report.settlementRevision()) return;
    settlements.put(report.paymentActionId(), report);
    LOG.info(
        "Recorded {} {} for order {}, revision {}: {}",
        report.action(),
        report.paymentActionId(),
        report.orderId(),
        report.settlementRevision(),
        report.isSettled() ? "settled" : "not settled");
  }

  /** Returns null when the body is missing, malformed or a JSON null. */
  private static <T> T read(ConsumerRecord<String, byte[]> request, Class<T> type) {
    if (request.value() == null) return null;
    try {
      return JSON.readValue(request.value(), type);
    } catch (JacksonException malformed) {
      return null;
    }
  }

  private FixtureBooking order(String orderId) {
    return orders.computeIfAbsent(orderId, FixtureBooking::new);
  }

  private Map<String, Object> quote(
      FixtureQuote.Request request, Instant at, boolean beforeCutover) {
    if (request == null
        || request.orderId() == null
        || FixtureQuoteCutover.KEY.equals(request.orderId())
        || !ORIGIN.equals(request.originSquadId())) return null;
    var quote = order(request.orderId()).quote(request, at, beforeCutover);
    var reply = reply(request.orderId());
    if (quote.terms() == null) {
      reply.put("status", "REJECTED");
      reply.put("error", error(quote.errorCode()));
      return reply;
    }
    Terms terms = quote.terms();
    reply.put("status", "QUOTED");
    reply.put("quoteId", terms.quoteId());
    reply.put("amountMinor", terms.amountMinor());
    reply.put("currency", terms.currency());
    reply.put("appliedDiscountId", terms.discountId());
    reply.put("discountAmountMinor", terms.discountMinor());
    reply.put("expiresAt", terms.expiresAt());
    return reply;
  }

  private Map<String, Object> create(Create request, Instant at) {
    if (request == null
        || !request.isUsable()
        || FixtureQuoteCutover.KEY.equals(request.orderId())
        || !ORIGIN.equals(request.originSquadId())) return null;
    var booking = order(request.orderId());
    var decision = booking.create(request, at);
    if (decision == null) return null;
    var reply = reply(request.orderId());
    boolean rejected = decision.status().equals(FixtureBooking.REJECTED);
    reply.put("bookingId", rejected ? null : booking.id());
    reply.put("bookingStatus", decision.status());
    reply.put("revision", decision.revision());
    if (rejected) {
      reply.put("paymentDecision", decision.payment());
      reply.put("error", error(decision.rejectionCode()));
    } else {
      reply.put("reviewEligibleFrom", request.checkInDate());
      reply.put("createdAt", decision.at());
    }
    return reply;
  }

  private Map<String, Object> cancel(Cancel request, Instant at) {
    if (request == null
        || !request.isUsable()
        || FixtureQuoteCutover.KEY.equals(request.orderId())
        || !ORIGIN.equals(request.originSquadId())) return null;
    var booking = order(request.orderId());
    var answer = booking.cancel(request, at);
    var reply = reply(request.orderId());
    reply.put("bookingId", null);
    reply.put("decision", answer.name());
    switch (answer) {
      case ACCEPTED -> {
        reply.put("bookingId", booking.id());
        reply.put("bookingStatus", FixtureBooking.CANCELLED_BY_CUSTOMER);
      }
      case TERMINAL_REJECTION -> {
        var closure = booking.closure();
        reply.put("revision", closure.revision());
        reply.put("rejectionCode", closure.rejectionCode());
        reply.put("paymentDecision", closure.payment());
      }
      case REJECTED -> {
        reply.put("bookingId", request.bookingId());
        reply.put("error", error("ERR_CANCELLATION_NOT_ALLOWED"));
      }
      case OUTCOME_UNKNOWN -> LOG.info("Cannot cancel unknown order {}", request.orderId());
    }
    return reply;
  }

  private Map<String, Object> status(StatusRequest request, Instant at) {
    if (request == null || request.orderId() == null || request.originSquadId() == null)
      return null;
    var reply = reply(request.orderId());
    var booking = ORIGIN.equals(request.originSquadId()) ? orders.get(request.orderId()) : null;
    var decision = booking == null ? null : booking.current(at);
    if (decision == null) {
      reply.put("result", "UNKNOWN");
      return reply;
    }
    boolean rejected = decision.status().equals(FixtureBooking.REJECTED);
    reply.put("result", rejected ? "TERMINAL_REJECTION" : "FOUND");
    reply.put("revision", decision.revision());
    if (rejected) reply.put("rejectionCode", decision.rejectionCode());
    else
      reply.put(
          "reservation", Map.of("bookingId", booking.id(), "bookingStatus", decision.status()));
    if (decision.payment() != null) reply.put("paymentDecision", decision.payment());
    return reply;
  }

  private static ProducerRecord<String, byte[]> outcome(
      String orderId, FixtureBooking booking, Decision decision) {
    var request = booking.request();
    var body = reply(orderId);
    body.put("originSquadId", request.originSquadId());
    body.put("bookingId", decision.status().equals(FixtureBooking.REJECTED) ? null : booking.id());
    body.put("revision", decision.revision());
    body.put("customerId", request.customerId());
    body.put("providerId", request.providerId());
    body.put("providerName", booking.hotel().providerName());
    body.put("roomName", booking.hotel().roomName());
    body.put("checkInDate", request.checkInDate());
    body.put("checkOutDate", request.checkOutDate());
    body.put("bookingStatus", decision.status());
    body.put(
        "decidedByRole",
        decision.status().equals(FixtureBooking.CANCELLED_BY_CUSTOMER)
            ? "CUSTOMER"
            : "RECEPTIONIST");
    body.put("paymentDecision", decision.payment());
    body.put("reviewEligibleFrom", request.checkInDate());
    body.put("decidedAt", decision.at());
    var message = new ProducerRecord<>(OUTCOME_TOPIC, orderId, JSON.writeValueAsBytes(body));
    var eventId = FixtureBooking.stableId("event", orderId, decision.revision());
    message.headers().add("eventId", eventId.getBytes(UTF_8));
    message.headers().add("occurredAt", decision.at().toString().getBytes(UTF_8));
    return message;
  }

  private static LinkedHashMap<String, Object> reply(String orderId) {
    var reply = new LinkedHashMap<String, Object>();
    reply.put("orderId", orderId);
    return reply;
  }

  private static Map<String, Object> error(String code) {
    return Map.of("errorCode", code, "message", "Synthetic provider rejected the request.");
  }
}
