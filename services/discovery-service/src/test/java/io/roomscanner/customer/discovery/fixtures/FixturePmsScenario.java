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

/** Commerce's side of one partner order: the messages of PR 379 and the time it sends them. */
class FixturePmsScenario {
  static final Instant START = Instant.parse("2026-12-26T03:00:00Z");
  static final Duration LONG_AFTER = Duration.ofMinutes(5);
  static final LocalDate ARRIVAL = LocalDate.of(2027, 1, 12);

  final String order = UUID.randomUUID().toString();
  final List<ConsumerRecord<String, byte[]>> history = new ArrayList<>();
  FixturePmsBookings pms = new FixturePmsBookings();
  Instant now = START;
  int rooms = 1;
  int nights = 1;
  LocalDate arrival = ARRIVAL;
  String replaces;

  void choose(FixturePmsCase choice) {
    if (choice == FixturePmsCase.NORMAL) return;
    rooms = choice.rooms();
    nights = choice.nights();
  }

  String quote() {
    return """
        {"roomId":"%s","squadCode":"SQUAD-9","checkIn":"%s","checkOut":"%s","quantity":%d,
        "orderId":"%s","replacesOrderId":%s,"guests":{"adults":4,"children":0},
        "successUrl":"https://cp.example/trips?partner=1&payment=returned",
        "cancelUrl":"https://cp.example/trips?partner=1"}"""
        .formatted(
            FixturePmsBookings.ROOM_ID,
            arrival,
            arrival.plusDays(nights),
            rooms,
            order,
            replaces == null ? "null" : "\"" + replaces + "\"");
  }

  String create(JsonNode price) {
    return """
        {"orderId":"%s","quoteId":"%s","roomId":"%s","squadCode":"SQUAD-9","checkIn":"%s",
        "checkOut":"%s","quantity":%d,"adults":4,"children":0,"customer":{"fullName":"Test Guest"},
        "payment":{"mode":"OWNER_COLLECTED","paymentSessionId":"%s"}}"""
        .formatted(
            order,
            price.path("quoteId").asString(""),
            FixturePmsBookings.ROOM_ID,
            arrival,
            arrival.plusDays(nights),
            rooms,
            price.path("paymentSessionId").asString(""));
  }

  String cancel() {
    return "{\"orderId\":\"%s\",\"reason\":\"Plans changed\",\"requestedAt\":\"%s\"}"
        .formatted(order, now);
  }

  ConsumerRecord<String, byte[]> request(String operation, String payload, int attempt) {
    var type =
        switch (operation) {
          case "quote" -> "QuoteRequest";
          case "create" -> "BookingRequest";
          default -> "CancellationRequest";
        };
    var envelope =
        """
        {"messageId":"%s","correlationId":"%s","type":"%s","version":1,"source":"CP",
        "squadCode":"SQUAD-10","replyTo":"pms.booking.%s.response","attempt":%d,"sentAt":"%s",
        "payload":%s}"""
            .formatted(
                UUID.randomUUID(), UUID.randomUUID(), type, operation, attempt, now, payload);
    var record =
        new ConsumerRecord<>(
            "pms.booking." + operation + ".request",
            0,
            history.size(),
            now.toEpochMilli(),
            TimestampType.CREATE_TIME,
            0,
            0,
            operation.equals("quote") ? FixturePmsBookings.ROOM_ID : order,
            envelope.getBytes(UTF_8),
            new RecordHeaders(),
            Optional.empty());
    history.add(record);
    return record;
  }

  JsonNode ask(String operation, String payload) {
    return json(pms.answer(request(operation, payload, 1)));
  }

  /** When Commerce receives each copy of the answer. */
  List<Duration> delays(String operation, String payload) {
    var request = request(operation, payload, 1);
    pms.answer(request);
    return pms.sendAfter(request);
  }

  JsonNode price() {
    return ask("quote", quote()).path("payload");
  }

  JsonNode book() {
    return ask("create", create(price()));
  }

  void later(Duration time) {
    now = now.plus(time);
  }

  List<JsonNode> outcomes() {
    return pms.due(now).stream().map(message -> json(message).path("payload")).toList();
  }

  /** All outcomes up to a time when nothing more can happen, one short line for each. */
  List<String> story() {
    later(LONG_AFTER);
    return outcomes().stream().map(FixturePmsScenario::line).toList();
  }

  static String line(JsonNode outcome) {
    var line = new StringBuilder(outcome.path("type").asString());
    for (var field : List.of("result", "failureCode", "cancelledBy"))
      if (outcome.path(field).isString()) line.append(' ').append(outcome.path(field).asString());
    if (outcome.path("version").isInt())
      line.append(' ')
          .append(outcome.at("/funds/status").asString())
          .append(" v")
          .append(outcome.path("version").asInt());
    return line.toString();
  }

  static JsonNode json(ProducerRecord<String, byte[]> message) {
    return FixturePmsMessages.JSON.readTree(message.value());
  }

  /** A deployment restarts the stand-in, which then only has the topics to learn from. */
  void restart() {
    pms = new FixturePmsBookings();
    history.forEach(pms::remember);
  }
}
