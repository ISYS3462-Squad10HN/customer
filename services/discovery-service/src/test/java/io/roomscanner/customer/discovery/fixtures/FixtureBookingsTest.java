package io.roomscanner.customer.discovery.fixtures;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.header.internals.RecordHeaders;
import org.apache.kafka.common.record.TimestampType;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The Testing stand-in must keep the published booking contract, whatever is lost or repeated. */
class FixtureBookingsTest {
  private static final JsonMapper JSON = new JsonMapper();
  private static final Instant START = Instant.parse("2026-12-23T03:00:00Z");
  private static final Duration LONG_AFTER = Duration.ofMinutes(5);
  // Tuesday to Thursday, so the weekend rule does not reduce the stock.
  private static final LocalDate ARRIVAL = LocalDate.of(2027, 1, 12);
  private static final LocalDate DEPARTURE = LocalDate.of(2027, 1, 14);

  private final String order = UUID.randomUUID().toString();
  private final List<ConsumerRecord<String, byte[]>> history = new ArrayList<>();
  private FixtureBookings bookings = new FixtureBookings();
  private Instant now = START;

  /** A hotel and one of its rooms as the room list shows them. */
  private record Choice(String providerId, String roomId, int price) {}

  private static Choice room(String market, String hotel) {
    var provider =
        FixtureDiscoveryApplication.providers(FixtureMarkets.get(market), ARRIVAL, DEPARTURE)
            .stream()
            .filter(candidate -> candidate.name().endsWith(hotel))
            .findFirst()
            .orElseThrow();
    var room = provider.rooms().getFirst();
    var listing = FixtureRoomList.project(market, provider.id(), room, true, true);
    return new Choice(provider.id(), listing.roomId(), room.price());
  }

  private static final Choice BAY = room("JP-TYO", "Tokyo Bay Hotel");

  private String stay(Choice choice, String tier) {
    return """
        "originSquadId":"SQUAD-10","orderId":"%s","providerId":"%s","roomId":"%s",
        "checkInDate":"%s","checkOutDate":"%s","roomQuantity":1,"adults":2,"children":0,
        "membershipTier":%s"""
        .formatted(order, choice.providerId(), choice.roomId(), ARRIVAL, DEPARTURE, tier);
  }

  private String stay(Choice choice) {
    return stay(choice, "\"STANDARD\"");
  }

  private static String payment(JsonNode quote) {
    return payment(quote.path("amountMinor").asLong(), quote.path("currency").asString(), START);
  }

  private static String payment(long amount, String currency, Instant capturedAt) {
    return """
        "payment":{"paymentId":"pay-1","status":"CAPTURED","amountMinor":%d,"currency":"%s",
        "providerReference":"pi_1","capturedAt":"%s"}"""
        .formatted(amount, currency, capturedAt);
  }

  private String create(Choice choice, JsonNode quote, String payment) {
    return "{%s,\"quoteId\":\"%s\",\"customerId\":\"cus-1\",%s}"
        .formatted(stay(choice), quote.path("quoteId").asString(), payment);
  }

  private String cancel(String bookingId, String customer, String payment) {
    return """
        {"originSquadId":"SQUAD-10","orderId":"%s","bookingId":%s,"customerId":"%s",
        "cancelledBy":"CUSTOMER","reason":null%s}"""
        .formatted(
            order,
            bookingId == null ? "null" : "\"" + bookingId + "\"",
            customer,
            payment == null ? "" : "," + payment);
  }

  private String statusRequest() {
    return "{\"originSquadId\":\"SQUAD-10\",\"orderId\":\"%s\"}".formatted(order);
  }

  private ConsumerRecord<String, byte[]> request(String exchange, String body) {
    var headers = new RecordHeaders();
    headers.add("correlationId", UUID.randomUUID().toString().getBytes(UTF_8));
    headers.add("replyTo", ("rs.pp.cp." + exchange + ".reply").getBytes(UTF_8));
    var record =
        new ConsumerRecord<>(
            "rs.cp.pp." + exchange + ".request",
            0,
            history.size(),
            now.toEpochMilli(),
            TimestampType.CREATE_TIME,
            0,
            0,
            order,
            body.getBytes(UTF_8),
            headers,
            Optional.empty());
    history.add(record);
    return record;
  }

  private JsonNode ask(String exchange, String body) {
    return json(bookings.answer(request(exchange, body)));
  }

  private static JsonNode json(ProducerRecord<String, byte[]> message) {
    return JSON.readTree(message.value());
  }

  private JsonNode status() {
    return ask("booking-status", statusRequest());
  }

  private List<JsonNode> outcomes() {
    return bookings.due(now).stream().map(FixtureBookingsTest::json).toList();
  }

  private JsonNode book(Choice choice) {
    var quote = ask("booking-quote", "{" + stay(choice) + "}");
    return ask("booking-create", create(choice, quote, payment(quote)));
  }

  private void later(Duration time) {
    now = now.plus(time);
  }

  /** A deployment restarts the stand-in, which then only has the topics to learn from. */
  private void restart(List<ConsumerRecord<String, byte[]>> messages) {
    bookings = new FixtureBookings();
    messages.forEach(bookings::remember);
  }

  @Test
  void quoteUsesTheListedPriceAndTheContractEnvelope() {
    var request = request("booking-quote", "{" + stay(BAY) + "}");
    var reply = bookings.answer(request);
    assertThat(reply.topic()).isEqualTo("rs.pp.cp.booking-quote.reply");
    assertThat(reply.key()).isEqualTo(order);
    assertThat(reply.headers().lastHeader("correlationId").value())
        .isEqualTo(request.headers().lastHeader("correlationId").value());
    var quote = json(reply);
    assertThat(quote.path("orderId").asString()).isEqualTo(order);
    assertThat(quote.path("status").asString()).isEqualTo("QUOTED");
    assertThat(quote.path("quoteId").asString()).isNotBlank().hasSizeLessThanOrEqualTo(64);
    assertThat(quote.path("amountMinor").asLong()).isEqualTo(BAY.price() * 100L * 2);
    assertThat(quote.path("currency").asString()).isEqualTo("USD");
    assertThat(quote.get("appliedDiscountId").isNull()).isTrue();
    assertThat(quote.path("discountAmountMinor").asLong()).isZero();
    assertThat(quote.path("expiresAt").asString())
        .isEqualTo(START.plus(Duration.ofMinutes(10)).toString());
  }

  @Test
  void aRepeatedQuoteKeepsItsIdPriceAndExpiry() {
    var first = ask("booking-quote", "{" + stay(BAY) + "}");
    later(Duration.ofMinutes(3));
    assertThat(ask("booking-quote", "{" + stay(BAY) + "}")).isEqualTo(first);
  }

  @Test
  void premiumGetsTenPercentOffAndKoreaIsPricedInWholeWon() {
    var seoul = room("KR-SEL", "Haneul Suites");
    var tier = "\"PREMIUM\",\"membershipValidUntil\":\"2027-06-01T00:00:00Z\"";
    var quote = ask("booking-quote", "{" + stay(seoul, tier) + "}");
    long gross = seoul.price() * 1400L * 2;
    assertThat(quote.path("currency").asString()).isEqualTo("KRW");
    assertThat(quote.path("discountAmountMinor").asLong()).isEqualTo(gross / 10);
    assertThat(quote.path("amountMinor").asLong()).isEqualTo(gross - gross / 10);
    assertThat(quote.path("appliedDiscountId").asString()).isNotBlank();
  }

  @Test
  void anUnusableQuoteRequestIsRejectedWithAReason() {
    var valid = "{" + stay(BAY) + "}";
    var other = room("KR-SEL", "Haneul Suites");
    assertRejectedQuote(
        valid
            .replace("\"roomQuantity\":1", "\"roomQuantity\":9")
            .replace("\"adults\":2", "\"adults\":9"),
        "ERR_ROOM_UNAVAILABLE");
    assertRejectedQuote(valid.replace(BAY.roomId(), other.roomId()), "ERR_ROOM_UNAVAILABLE");
    assertRejectedQuote(valid.replace("2027-01-12", "2026-12-01"), "ERR_ROOM_UNAVAILABLE");
    assertRejectedQuote(
        valid.replace("\"roomQuantity\":1", "\"roomQuantity\":3"), "ERR_INVALID_REQUEST");
    assertRejectedQuote(valid.replace("2027-01-14", "2027-01-12"), "ERR_INVALID_REQUEST");
    assertRejectedQuote(valid.replace("STANDARD", "PREMIUM"), "ERR_INVALID_REQUEST");
    assertRejectedQuote(
        "{" + stay(BAY, "\"PREMIUM\",\"membershipValidUntil\":\"2026-12-01T00:00:00Z\"") + "}",
        "ERR_INVALID_REQUEST");
  }

  private void assertRejectedQuote(String body, String code) {
    bookings = new FixtureBookings();
    var reply = ask("booking-quote", body);
    assertThat(reply.path("status").asString()).isEqualTo("REJECTED");
    assertThat(reply.path("error").path("errorCode").asString()).isEqualTo(code);
    assertThat(reply.path("error").path("message").asString()).isNotBlank();
    assertThat(reply.has("quoteId")).isFalse();
  }

  @Test
  void aPaidBookingWaitsForTheHotelAndIsThenConfirmed() {
    var created = book(BAY);
    assertThat(created.path("bookingStatus").asString()).isEqualTo("PENDING_APPROVAL");
    assertThat(created.path("revision").asLong()).isEqualTo(1);
    assertThat(created.path("bookingId").asString()).isNotBlank();
    assertThat(created.has("paymentDecision")).isFalse();
    assertThat(outcomes()).as("the customer first sees the booking waiting").isEmpty();
    assertStatus("PENDING_APPROVAL", 1);

    later(LONG_AFTER);
    var message = bookings.due(now).getFirst();
    assertThat(message.topic()).isEqualTo("rs.pp.cp.booking-outcome");
    assertThat(message.key()).isEqualTo(order);
    assertThat(message.headers().lastHeader("eventId").value()).isNotEmpty();
    assertThat(message.headers().lastHeader("occurredAt").value()).isNotEmpty();
    var outcome = json(message);
    assertThat(outcome.path("originSquadId").asString()).isEqualTo("SQUAD-10");
    assertThat(outcome.path("bookingStatus").asString()).isEqualTo("CONFIRMED");
    assertThat(outcome.path("revision").asLong()).isEqualTo(2);
    assertThat(outcome.get("bookingId")).isEqualTo(created.get("bookingId"));
    assertThat(outcome.path("decidedAt").asString()).isNotBlank();
    assertDecision(outcome, "RELEASE");
    assertThat(outcomes()).as("an outcome is sent once").isEmpty();

    var status = assertStatus("CONFIRMED", 2);
    assertThat(status.get("paymentDecision")).isEqualTo(outcome.get("paymentDecision"));
  }

  @Test
  void aRepeatedCreateGetsTheSameBooking() {
    var quote = ask("booking-quote", "{" + stay(BAY) + "}");
    var body = create(BAY, quote, payment(quote));
    var first = ask("booking-create", body);
    later(LONG_AFTER);
    assertThat(ask("booking-create", body)).isEqualTo(first);
    assertThat(outcomes()).hasSize(1);
  }

  @Test
  void aCreateThatDoesNotMatchItsQuoteIsRejectedWithARefund() {
    var quote = ask("booking-quote", "{" + stay(BAY) + "}");
    var valid = create(BAY, quote, payment(quote));
    assertRefundedCreate(
        quote, create(BAY, quote, payment(1, "USD", START)), "ERR_PRICE_MISMATCH", 1);
    long amount = quote.path("amountMinor").asLong();
    assertRefundedCreate(
        quote,
        valid.replace(quote.path("quoteId").asString(), "another"),
        "ERR_PRICE_MISMATCH",
        amount);
    assertRefundedCreate(
        quote, valid.replace("\"adults\":2", "\"adults\":3"), "ERR_PRICE_MISMATCH", amount);
    var atExpiry = Instant.parse(quote.path("expiresAt").asString());
    assertRefundedCreate(
        quote, create(BAY, quote, payment(amount, "USD", atExpiry)), "ERR_QUOTE_EXPIRED", amount);
  }

  private void assertRefundedCreate(JsonNode quote, String body, String code, long amount) {
    bookings = new FixtureBookings();
    now = START;
    assertThat(ask("booking-quote", "{" + stay(BAY) + "}").path("quoteId").asString())
        .isEqualTo(quote.path("quoteId").asString());
    var reply = ask("booking-create", body);
    assertThat(reply.path("bookingStatus").asString()).isEqualTo("REJECTED");
    assertThat(reply.get("bookingId").isNull()).isTrue();
    assertThat(reply.path("error").path("errorCode").asString()).isEqualTo(code);
    assertDecision(reply, "REFUND");
    assertThat(reply.path("paymentDecision").path("amountMinor").asLong()).isEqualTo(amount);

    var status = status();
    assertThat(status.path("result").asString()).isEqualTo("TERMINAL_REJECTION");
    assertThat(status.path("rejectionCode").asString()).isEqualTo(code);
    assertThat(status.get("paymentDecision")).isEqualTo(reply.get("paymentDecision"));
    later(LONG_AFTER);
    assertThat(outcomes()).isEmpty();
  }

  @Test
  void anUnknownOrderIsReportedAsUnknownWithoutAMoneyDecision() {
    var status = status();
    assertThat(status.path("result").asString()).isEqualTo("UNKNOWN");
    assertThat(status.has("paymentDecision") || status.has("revision")).isFalse();
    var cancel = ask("booking-cancel", cancel("booking-from-elsewhere", "cus-1", null));
    assertThat(cancel.path("decision").asString()).isEqualTo("OUTCOME_UNKNOWN");
    assertThat(cancel.has("paymentDecision") || cancel.has("bookingStatus")).isFalse();
  }

  @Test
  void aCustomerCanCancelBeforeAndAfterTheHotelConfirms() {
    for (var wait : List.of(Duration.ofSeconds(1), LONG_AFTER)) {
      bookings = new FixtureBookings();
      history.clear();
      now = START;
      var created = book(BAY);
      later(wait);
      int confirmations = outcomes().size();
      var bookingId = created.path("bookingId").asString();
      var reply = ask("booking-cancel", cancel(bookingId, "cus-1", null));
      assertThat(reply.path("decision").asString()).isEqualTo("ACCEPTED");
      assertThat(reply.path("bookingStatus").asString()).isEqualTo("CANCELLED_BY_CUSTOMER");
      assertThat(reply.path("bookingId").asString()).isEqualTo(bookingId);
      assertThat(reply.has("paymentDecision") || reply.has("revision")).isFalse();

      var outcome = outcomes();
      assertThat(outcome).hasSize(1);
      assertThat(outcome.getFirst().path("bookingStatus").asString())
          .isEqualTo("CANCELLED_BY_CUSTOMER");
      assertDecision(outcome.getFirst(), "REFUND");
      assertStatus("CANCELLED_BY_CUSTOMER", confirmations + 2);
      later(LONG_AFTER);
      assertThat(outcomes()).as("the hotel does not decide a cancelled booking").isEmpty();
      assertThat(ask("booking-cancel", cancel(bookingId, "cus-1", null))).isEqualTo(reply);
    }
  }

  @Test
  void onlyTheCustomerWhoBookedCanCancel() {
    var bookingId = book(BAY).path("bookingId").asString();
    var reply = ask("booking-cancel", cancel(bookingId, "someone-else", null));
    assertThat(reply.path("decision").asString()).isEqualTo("REJECTED");
    assertThat(reply.path("error").path("errorCode").asString()).isNotBlank();
    assertStatus("PENDING_APPROVAL", 1);
  }

  @Test
  void aCancellationBeforeTheCreateClosesTheOrderForGood() {
    var quote = ask("booking-quote", "{" + stay(BAY) + "}");
    var cancelled = ask("booking-cancel", cancel(null, "cus-1", payment(quote)));
    assertThat(cancelled.path("decision").asString()).isEqualTo("TERMINAL_REJECTION");
    assertThat(cancelled.path("rejectionCode").asString()).isEqualTo("ERR_CANCELLED_BEFORE_CREATE");
    assertThat(cancelled.has("bookingStatus") || cancelled.has("error")).isFalse();
    assertDecision(cancelled, "REFUND");

    later(Duration.ofSeconds(5));
    var late = ask("booking-create", create(BAY, quote, payment(quote)));
    assertThat(late.path("bookingStatus").asString()).isEqualTo("REJECTED");
    assertThat(late.path("error").path("errorCode").asString())
        .isEqualTo("ERR_CANCELLED_BEFORE_CREATE");
    assertThat(late.get("revision")).isEqualTo(cancelled.get("revision"));
    assertThat(late.get("paymentDecision")).isEqualTo(cancelled.get("paymentDecision"));
    assertThat(status().get("paymentDecision")).isEqualTo(cancelled.get("paymentDecision"));
    later(LONG_AFTER);
    assertThat(outcomes()).isEmpty();
  }

  @Test
  void aCancellationWithoutABookingIdStillFindsTheBooking() {
    var quote = ask("booking-quote", "{" + stay(BAY) + "}");
    ask("booking-create", create(BAY, quote, payment(quote)));
    later(Duration.ofSeconds(1));
    var reply = ask("booking-cancel", cancel(null, "cus-1", payment(quote)));
    assertThat(reply.path("decision").asString()).isEqualTo("ACCEPTED");
    assertThat(reply.path("bookingId").asString()).isNotBlank();
  }

  @Test
  void oneHotelInEachCityDeclinesEveryBooking() {
    for (var hotel : List.of(room("JP-TYO", "Nami Hostel"), room("KR-SEL", "Nabi Hostel"))) {
      bookings = new FixtureBookings();
      now = START;
      var bookingId = book(hotel).path("bookingId").asString();
      later(LONG_AFTER);
      var outcomes = outcomes();
      assertThat(outcomes).hasSize(1);
      assertThat(outcomes.getFirst().path("bookingStatus").asString()).isEqualTo("REJECTED");
      assertThat(outcomes.getFirst().get("bookingId").isNull()).isTrue();
      assertDecision(outcomes.getFirst(), "REFUND");
      var status = status();
      assertThat(status.path("result").asString()).isEqualTo("TERMINAL_REJECTION");
      assertThat(status.has("reservation")).isFalse();
      var refused = ask("booking-cancel", cancel(bookingId, "cus-1", null));
      assertThat(refused.path("decision").asString()).isEqualTo("REJECTED");
    }
  }

  @Test
  void oneHotelInEachCityConfirmsAndLaterCancels() {
    for (var hotel : List.of(room("JP-TYO", "Tsubaki Villa"), room("KR-SEL", "Haebit Villa"))) {
      bookings = new FixtureBookings();
      now = START;
      book(hotel);
      later(LONG_AFTER);
      var outcomes = outcomes();
      assertThat(outcomes)
          .extracting(outcome -> outcome.path("bookingStatus").asString())
          .containsExactly("CONFIRMED", "CANCELLED_BY_PROVIDER");
      assertDecision(outcomes.getFirst(), "RELEASE");
      assertDecision(outcomes.getLast(), "REFUND");
      assertThat(outcomes.getLast().path("paymentDecision").path("paymentActionId"))
          .isNotEqualTo(outcomes.getFirst().path("paymentDecision").path("paymentActionId"));
      assertStatus("CANCELLED_BY_PROVIDER", 3);
    }
  }

  @Test
  void aRestartRebuildsTheSameAnswersFromTheTopicsInAnyOrder() {
    var created = book(BAY);
    later(LONG_AFTER);
    ask("booking-cancel", cancel(created.path("bookingId").asString(), "cus-1", null));
    var before = status();
    var sent = outcomes();
    var messages = List.copyOf(history);
    restart(messages.reversed());
    assertThat(status()).isEqualTo(before);
    assertThat(outcomes()).as("Commerce ignores the repeats").isEqualTo(sent);
    assertThat(ask("booking-create", new String(messages.get(1).value(), UTF_8)))
        .isEqualTo(created);
  }

  @Test
  void aRestartKeepsAnOldBookingWhoseArrivalDayHasPassed() {
    var today = START.atZone(java.time.ZoneId.of("Asia/Tokyo")).toLocalDate();
    var soon =
        "{"
            + stay(BAY)
                .replace(ARRIVAL.toString(), today.toString())
                .replace(DEPARTURE.toString(), today.plusDays(1).toString())
            + "}";
    var quote = ask("booking-quote", soon);
    assertThat(quote.path("status").asString()).isEqualTo("QUOTED");
    later(Duration.ofDays(3));
    restart(List.copyOf(history));
    assertThat(ask("booking-quote", soon)).isEqualTo(quote);
  }

  @Test
  void messagesOutsideTheContractAreIgnored() {
    assertThat(bookings.answer(request("booking-quote", "not json"))).isNull();
    assertThat(bookings.answer(request("booking-quote", "null"))).isNull();
    assertThat(bookings.answer(request("booking-status", "{\"orderId\":\"another\"}"))).isNull();
    var quote = ask("booking-quote", "{" + stay(BAY) + "}");
    assertThat(
            bookings.answer(
                request("booking-create", create(BAY, quote, "\"payment\":{\"status\":\"X\"}"))))
        .isNull();
    var wrongReply = request("booking-status", statusRequest());
    wrongReply.headers().remove("replyTo");
    wrongReply.headers().add("replyTo", "rs.pp.cp.booking-quote.reply".getBytes(UTF_8));
    assertThat(bookings.answer(wrongReply)).isNull();
    assertThat(status().path("result").asString()).isEqualTo("UNKNOWN");
  }

  @Test
  void aSettlementReportNeedsNoAnswer() {
    book(BAY);
    var report =
        new ConsumerRecord<>(
            "rs.cp.pp.payment-settlement", 0, 0, order, "{\"orderId\":\"x\"}".getBytes(UTF_8));
    assertThat(bookings.answer(report)).isNull();
  }

  private JsonNode assertStatus(String bookingStatus, int revision) {
    var status = status();
    assertThat(status.path("result").asString()).isEqualTo("FOUND");
    assertThat(status.path("revision").asInt()).isEqualTo(revision);
    assertThat(status.path("reservation").path("bookingStatus").asString())
        .isEqualTo(bookingStatus);
    assertThat(status.path("reservation").path("bookingId").asString()).isNotBlank();
    return status;
  }

  private static void assertDecision(JsonNode message, String action) {
    var decision = message.path("paymentDecision");
    assertThat(decision.path("action").asString()).isEqualTo(action);
    assertThat(decision.path("paymentActionId").asString()).isNotBlank();
    assertThat(decision.path("amountMinor").asLong()).isPositive();
    assertThat(decision.path("currency").asString()).matches("[A-Z]{3}");
  }
}
