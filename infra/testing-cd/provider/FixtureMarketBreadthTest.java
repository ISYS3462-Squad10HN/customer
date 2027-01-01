package io.roomscanner.customer.discovery.fixtures;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.TemporalAdjusters;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.header.internals.RecordHeaders;
import org.apache.kafka.common.record.TimestampType;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** Expanded Testing-only PP stock must support the Event and Commerce fixture exchanges too. */
class FixtureMarketBreadthTest {
  private static final JsonMapper JSON = new JsonMapper();
  private static final Instant NOW = Instant.now();
  // A midweek stay avoids the fixture-specific weekend inventory reduction.
  private static final LocalDate ARRIVAL =
      LocalDate.ofInstant(NOW, ZoneId.of("Asia/Tokyo"))
          .plusDays(30)
          .with(TemporalAdjusters.next(DayOfWeek.TUESDAY));
  private static final LocalDate DEPARTURE = ARRIVAL.plusDays(2);

  private static List<FixtureMarkets> ppMarkets() {
    var markets =
        FixtureMarkets.all().stream()
            .filter(market -> market.code().startsWith("JP-") || market.code().startsWith("KR-"))
            .toList();
    assertThat(markets).anyMatch(market -> market.code().startsWith("JP-"));
    assertThat(markets).anyMatch(market -> market.code().startsWith("KR-"));
    return markets;
  }

  @Test
  void everyExpandedProviderMarketOffersEventSuggestionsFromItsOwnAvailableRooms() {
    var portal = new FixtureProviderPortal(TestingCatalogue.syntheticCatalogue("", ""), true);
    for (var original : ppMarkets()) {
      var market = TestingCatalogue.market(original);
      var providers = FixtureDiscoveryApplication.providers(market, ARRIVAL, DEPARTURE);
      var eligible =
          providers.stream()
              .filter(provider -> provider.rooms().stream().anyMatch(room -> room.quantity() > 0))
              .toList();
      assertThat(eligible).as(market.code()).isNotEmpty();
      var favourite = UUID.randomUUID().toString();
      var event =
          new FixtureEventSuggestions.Request(
              favourite,
              UUID.randomUUID().toString(),
              "Synthetic fixture festival",
              market.city(),
              market.code().substring(0, 2),
              market.code(),
              ARRIVAL,
              DEPARTURE.minusDays(1));
      var message =
          portal.answer(
              wire(
                  "rs.cp.pp.event-suggestion.request",
                  "rs.pp.cp.event-suggestion.reply",
                  favourite,
                  event));
      assertThat(message).as(market.code()).isNotNull();
      assertThat(message.topic()).as(market.code()).isEqualTo("rs.pp.cp.event-suggestion.reply");
      var reply = JSON.readTree(message.value());
      assertThat(reply.path("status").asString()).as(market.code()).isEqualTo("SUCCESS");
      assertThat(reply.path("eventCityCode").asString()).as(market.code()).isEqualTo(market.code());
      var top = reply.path("topProviders").valueStream().toList();
      assertThat(top).as(market.code()).hasSize(Math.min(2, eligible.size()));
      assertThat(top)
          .extracting(item -> item.path("providerId").asString())
          .as(market.code())
          .doesNotHaveDuplicates();
      for (var item : top) {
        var provider =
            eligible.stream()
                .filter(p -> p.id().equals(item.path("providerId").asString()))
                .findFirst()
                .orElseThrow();
        var rooms = provider.rooms().stream().filter(room -> room.quantity() > 0).toList();
        assertThat(item.path("pricePerNight").asInt())
            .as(market.code())
            .isEqualTo(
                rooms.stream()
                    .mapToInt(FixtureDiscoveryApplication.Room::price)
                    .min()
                    .orElseThrow());
        assertThat(item.path("availableRooms").asInt())
            .as(market.code())
            .isEqualTo(rooms.stream().mapToInt(FixtureDiscoveryApplication.Room::quantity).sum());
      }
    }
  }

  @Test
  void everyExpandedProviderMarketQuotesItsListedRoomWithoutExpandingTheLocalPreview() {
    var bookings = new FixtureBookings();
    int previewMarkets = 0;
    for (var original : ppMarkets()) {
      var preview = FixtureDiscoveryApplication.providers(original, ARRIVAL, DEPARTURE);
      if (original.basePrice() > 0) {
        assertThat(preview).as(original.code()).isNotEmpty();
        previewMarkets++;
      } else {
        assertThat(preview).as(original.code()).isEmpty();
      }
      var market = TestingCatalogue.market(original);
      var provider =
          FixtureDiscoveryApplication.providers(market, ARRIVAL, DEPARTURE).stream()
              .filter(p -> p.rooms().stream().anyMatch(room -> room.quantity() > 0))
              .findFirst()
              .orElseThrow();
      var room = provider.rooms().stream().filter(r -> r.quantity() > 0).findFirst().orElseThrow();
      var listed = FixtureRoomList.project(market.code(), provider.id(), room, true, true);
      var order = UUID.randomUUID().toString();
      var request =
          new FixtureQuote.Request(
              "SQUAD-10",
              order,
              provider.id(),
              listed.roomId(),
              ARRIVAL,
              DEPARTURE,
              1,
              1,
              0,
              "STANDARD",
              null);
      var message =
          bookings.answer(
              wire(
                  "rs.cp.pp.booking-quote.request",
                  "rs.pp.cp.booking-quote.reply",
                  order,
                  request));
      assertThat(message).as(market.code()).isNotNull();
      assertThat(message.topic()).as(market.code()).isEqualTo("rs.pp.cp.booking-quote.reply");
      var quote = JSON.readTree(message.value());
      assertThat(quote.path("status").asString()).as(market.code()).isEqualTo("QUOTED");
      assertThat(quote.path("quoteId").asString()).as(market.code()).isNotBlank();
      assertThat(quote.path("amountMinor").asLong()).as(market.code()).isPositive();
      var discount = quote.path("discountAmountMinor");
      assertThat(discount.isIntegralNumber()).as(market.code()).isTrue();
      assertThat(discount.canConvertToLong()).as(market.code()).isTrue();
      assertThat(discount.asLong()).as(market.code()).isZero();
    }
    assertThat(previewMarkets).isPositive().isLessThan(ppMarkets().size());
  }

  private static ConsumerRecord<String, byte[]> wire(
      String topic, String replyTo, String key, Object body) {
    var headers = new RecordHeaders();
    headers.add("correlationId", UUID.randomUUID().toString().getBytes(UTF_8));
    headers.add("replyTo", replyTo.getBytes(UTF_8));
    return new ConsumerRecord<>(
        topic,
        0,
        0,
        NOW.toEpochMilli(),
        TimestampType.CREATE_TIME,
        0,
        0,
        key,
        JSON.writeValueAsBytes(body),
        headers,
        Optional.empty());
  }
}
