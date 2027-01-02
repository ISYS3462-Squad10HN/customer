package io.roomscanner.customer.discovery.fixtures;

import io.roomscanner.customer.discovery.fixtures.FixtureDiscoveryApplication.Provider;
import io.roomscanner.customer.discovery.fixtures.FixtureDiscoveryApplication.Room;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Predicate;

/** Suggests the best rated synthetic hotels with free rooms during a saved event. */
final class FixtureEventSuggestions {
  private static final int MOST_HOTELS = 2;

  /** Longer than Event's 60-second retry, so a second request is already on its way. */
  private static final Duration LATE = Duration.ofSeconds(70);

  private static final Comparator<Map<String, Object>> BEST_FIRST =
      Comparator.<Map<String, Object>, BigDecimal>comparing(
              hotel -> (BigDecimal) hotel.get("overallRating"))
          .reversed()
          .thenComparing(hotel -> (String) hotel.get("providerId"));

  record Request(
      String favoriteId,
      String eventId,
      String eventName,
      String eventCity,
      String eventCountry,
      String eventCityCode,
      LocalDate eventStartDate,
      LocalDate eventEndDate) {
    private boolean isValid() {
      return favoriteId != null
          && eventId != null
          && eventName != null
          && eventCity != null
          && eventCountry != null
          && eventCityCode != null
          && eventStartDate != null
          && eventEndDate != null
          && !eventEndDate.isBefore(eventStartDate);
    }

    private boolean isNamed(String testPhrase) {
      return eventName.toLowerCase(Locale.ROOT).contains(testPhrase);
    }
  }

  record Stay(LocalDate arrival, LocalDate checkout) {}

  private FixtureEventSuggestions() {}

  static List<Duration> sendAfter(Request request) {
    var delivery =
        request == null ? FixtureDelivery.NORMAL : FixtureDelivery.forEvent(request.eventName());
    return delivery == FixtureDelivery.LATE ? List.of(LATE) : delivery.sendAfter();
  }

  /** Returns null for an unusable request, because the contract has no error reply for it. */
  static Map<String, Object> reply(Request request, Predicate<String> serves) {
    return reply(request, serves, Instant.now());
  }

  static Map<String, Object> reply(Request request, Predicate<String> serves, Instant now) {
    if (request == null || !request.isValid()) return null;
    var market = TestingCatalogue.market(FixtureMarkets.get(request.eventCityCode()));
    if (request.isNamed("test unknown location")
        || market == null
        || !serves.test(market.code())
        || !market.code().startsWith(request.eventCountry() + "-"))
      return reply(request, "INVALID_LOCATION", List.of(), now);
    var hotels =
        request.isNamed("test no rooms")
            ? List.<Map<String, Object>>of()
            : best(market, request, now);
    return reply(request, hotels.isEmpty() ? "NO_AVAILABLE_PROVIDERS" : "SUCCESS", hotels, now);
  }

  static Stay stayFor(LocalDate start, LocalDate end, LocalDate today) {
    if (today.isAfter(end)) return null;
    var arrival = start.isBefore(today) ? today : start;
    return new Stay(arrival, arrival.equals(end) ? end.plusDays(1) : end);
  }

  private static List<Map<String, Object>> best(
      FixtureMarkets market, Request request, Instant now) {
    var zone = ZoneId.of(market.code().startsWith("KR-") ? "Asia/Seoul" : "Asia/Tokyo");
    var today = LocalDate.ofInstant(now, zone);
    var stay = stayFor(request.eventStartDate(), request.eventEndDate(), today);
    if (stay == null
        || !TestingCatalogue.withinFixtureWindow(stay.arrival(), stay.checkout(), today))
      return List.of();
    return FixtureDiscoveryApplication.providers(market, stay.arrival(), stay.checkout()).stream()
        .filter(provider -> provider.rooms().stream().anyMatch(room -> room.quantity() > 0))
        .map(FixtureEventSuggestions::hotel)
        .sorted(BEST_FIRST)
        .limit(MOST_HOTELS)
        .toList();
  }

  private static Map<String, Object> hotel(Provider provider) {
    var free = provider.rooms().stream().filter(room -> room.quantity() > 0).toList();
    return Map.of(
        "providerId", provider.id(),
        "accommodationProviderName", provider.name(),
        "name", provider.name(),
        "type", provider.category(),
        "pricePerNight", free.stream().mapToInt(Room::price).min().orElseThrow(),
        "overallRating", rating(provider.id()),
        "availableRooms", free.stream().mapToInt(Room::quantity).sum());
  }

  /** Invented, from 3.0 to 5.0, and always the same for one hotel. */
  private static BigDecimal rating(String providerId) {
    return BigDecimal.valueOf(30L + Math.floorMod(providerId.hashCode(), 21), 1);
  }

  private static Map<String, Object> reply(
      Request request, String status, List<Map<String, Object>> hotels, Instant now) {
    var reply = new LinkedHashMap<String, Object>();
    reply.put("favoriteId", request.favoriteId());
    reply.put("eventId", request.eventId());
    reply.put("eventCity", request.eventCity());
    reply.put("eventCountry", request.eventCountry());
    reply.put("eventCityCode", request.eventCityCode());
    reply.put("status", status);
    reply.put("publishedAt", now.toString());
    reply.put("topProviders", hotels);
    return reply;
  }
}
