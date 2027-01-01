package io.roomscanner.customer.discovery.fixtures;

import static java.nio.charset.StandardCharsets.UTF_8;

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
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Commerce's side of one order: its contract messages and the time it sends them. */
class FixtureBookingScenario {
  private static final JsonMapper JSON = new JsonMapper();
  static final Instant START = Instant.parse("2026-12-23T03:00:00Z");
  static final Duration LONG_AFTER = Duration.ofMinutes(5);
  // Tuesday to Thursday, so the weekend rule does not reduce the stock.
  static final LocalDate ARRIVAL = LocalDate.of(2027, 1, 12);
  static final LocalDate DEPARTURE = LocalDate.of(2027, 1, 14);

  final String order = UUID.randomUUID().toString();
  final List<ConsumerRecord<String, byte[]>> history = new ArrayList<>();

  // Isolated in-memory writer. The signed worker constructs a reader-only bridge.
  static FixtureBookings freshBookings() {
    return new FixtureBookings(new FixtureQuoteCutover.Session(), true);
  }

  FixtureBookings bookings = freshBookings();
  Instant now = START;
  LocalDate departure = DEPARTURE;

  /** A hotel and one of its rooms as the room list shows them. */
  record Choice(String providerId, String roomId, int price) {}

  static Choice room(String market, String hotel) {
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

  static final Choice BAY = room("JP-TYO", "Tokyo Bay Hotel");

  String stay(Choice choice, String tier) {
    return """
        "originSquadId":"SQUAD-10","orderId":"%s","providerId":"%s","roomId":"%s",
        "checkInDate":"%s","checkOutDate":"%s","roomQuantity":1,"adults":2,"children":0,
        "membershipTier":%s"""
        .formatted(order, choice.providerId(), choice.roomId(), ARRIVAL, departure, tier);
  }

  String stay(Choice choice) {
    return stay(choice, "\"STANDARD\"");
  }

  static String payment(JsonNode quote) {
    return payment(quote.path("amountMinor").asLong(), quote.path("currency").asString(), START);
  }

  static String payment(long amount, String currency, Instant capturedAt) {
    return """
        "payment":{"paymentId":"pay-1","status":"CAPTURED","amountMinor":%d,"currency":"%s",
        "providerReference":"pi_1","capturedAt":"%s"}"""
        .formatted(amount, currency, capturedAt);
  }

  String create(Choice choice, JsonNode quote, String payment) {
    return "{%s,\"quoteId\":\"%s\",\"customerId\":\"cus-1\",%s}"
        .formatted(stay(choice), quote.path("quoteId").asString(), payment);
  }

  String cancel(String bookingId, String customer, String payment) {
    return """
        {"originSquadId":"SQUAD-10","orderId":"%s","bookingId":%s,"customerId":"%s",
        "cancelledBy":"CUSTOMER","reason":null%s}"""
        .formatted(
            order,
            bookingId == null ? "null" : "\"" + bookingId + "\"",
            customer,
            payment == null ? "" : "," + payment);
  }

  String statusRequest() {
    return "{\"originSquadId\":\"SQUAD-10\",\"orderId\":\"%s\"}".formatted(order);
  }

  ConsumerRecord<String, byte[]> request(String exchange, String body) {
    var headers = new RecordHeaders();
    headers.add("correlationId", UUID.randomUUID().toString().getBytes(UTF_8));
    headers.add("replyTo", ("rs.pp.cp." + exchange + ".reply").getBytes(UTF_8));
    var record =
        new ConsumerRecord<>(
            exchange.equals("payment-settlement")
                ? "rs.cp.pp.payment-settlement"
                : "rs.cp.pp." + exchange + ".request",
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

  JsonNode ask(String exchange, String body) {
    return json(bookings.answer(request(exchange, body)));
  }

  static JsonNode json(ProducerRecord<String, byte[]> message) {
    return JSON.readTree(message.value());
  }

  JsonNode status() {
    return ask("booking-status", statusRequest());
  }

  List<JsonNode> outcomes() {
    return bookings.due(now).stream().map(FixtureBookingScenario::json).toList();
  }

  JsonNode book(Choice choice) {
    var quote = ask("booking-quote", "{" + stay(choice) + "}");
    return ask("booking-create", create(choice, quote, payment(quote)));
  }

  void later(Duration time) {
    now = now.plus(time);
  }

  /** A deployment restarts the stand-in, which then only has the topics to learn from. */
  void restart(List<ConsumerRecord<String, byte[]>> messages) {
    bookings = freshBookings();
    bookings.restore(messages);
  }
}
