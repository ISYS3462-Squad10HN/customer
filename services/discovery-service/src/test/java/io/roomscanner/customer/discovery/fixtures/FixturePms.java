package io.roomscanner.customer.discovery.fixtures;

import static java.nio.charset.StandardCharsets.UTF_8;

import io.roomscanner.customer.discovery.application.SearchProviders.Category;
import io.roomscanner.customer.discovery.application.SearchProviders.RoomType;
import io.roomscanner.customer.discovery.application.SharedCatalogue;
import io.roomscanner.customer.discovery.fixtures.FixturePmsHotel.Amenity;
import io.roomscanner.customer.discovery.fixtures.FixturePmsHotel.City;
import io.roomscanner.customer.discovery.fixtures.FixturePmsHotel.Room;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Answers the city, hotel and room requests of PMS Part 1 with synthetic hotels. It lives on the
 * test classpath, so only the Testing image carries it.
 */
final class FixturePms implements FixtureResponder {
  private static final Logger LOG = LoggerFactory.getLogger(FixturePms.class);
  private static final JsonMapper JSON = new JsonMapper();
  private static final String OWNER = "SQUAD-9";
  private static final String ROOMS = "pms.search.rooms.request";
  private static final String PROVIDERS = "pms.search.providers.request";

  /** Request topic to message type, without the "Request" or "Response" at its end. */
  private static final Map<String, String> TYPES =
      Map.of(
          "pms.search.cities.request",
          "CityList",
          PROVIDERS,
          "ProviderSearch",
          ROOMS,
          "RoomListings");

  /** CP allows the PMS 1.85 seconds in all, so the general slow case would be too late here. */
  private static final Duration SLOW = Duration.ofSeconds(1);

  private static final String UNAVAILABLE_TEXT = "test unavailable";
  private static final int DEFAULT_LIMIT = 20;
  private static final int MAX_LIMIT = 50;
  private static final int MAX_QUERY = 100;

  private enum MatchMode {
    ALL,
    ANY
  }

  private record Criteria(
      String q,
      Set<RoomType> roomTypes,
      Set<Category> providerCategories,
      Set<Amenity> amenities,
      MatchMode matchMode,
      Integer limit,
      String cursor,
      String providerId,
      String roomId) {
    int size() {
      return limit == null ? DEFAULT_LIMIT : limit;
    }

    boolean isValid() {
      return size() >= 1 && size() <= MAX_LIMIT && (q == null || q.strip().length() <= MAX_QUERY);
    }

    /** One room must have a chosen type and every chosen amenity. */
    boolean accepts(Room room) {
      return (roomTypes == null || roomTypes.isEmpty() || roomTypes.contains(room.type()))
          && (amenities == null || room.amenities().containsAll(amenities));
    }

    boolean accepts(FixturePmsHotel hotel) {
      return (isTestPhrase(q) || hotel.name().toLowerCase(Locale.ROOT).contains(text(q)))
          && (providerCategories == null
              || providerCategories.isEmpty()
              || providerCategories.contains(hotel.category()));
    }

    /** A cursor works only for the search that issued it. */
    String cursorAt(City city, int offset) {
      var search =
          List.of(
              city,
              text(q),
              String.valueOf(roomTypes),
              String.valueOf(providerCategories),
              String.valueOf(amenities),
              String.valueOf(providerId),
              size(),
              offset);
      return UUID.nameUUIDFromBytes(search.toString().getBytes(UTF_8)).toString();
    }
  }

  private static final class Refusal extends RuntimeException {
    private final String code;

    Refusal(String code) {
      super(code, null, false, false);
      this.code = code;
    }

    boolean isRetryable() {
      return code.equals("SEARCH_UNAVAILABLE");
    }
  }

  @Override
  public String[] requestTopics() {
    return TYPES.keySet().toArray(String[]::new);
  }

  @Override
  public List<Duration> sendAfter(ConsumerRecord<String, byte[]> request) {
    var payload = read(request).path("payload");
    var delivery =
        switch (request.topic()) {
          case PROVIDERS -> FixtureDelivery.forSearch(payload.path("q").asString(""));
          case ROOMS ->
              FixturePmsHotel.ALL.stream()
                  .filter(hotel -> hotel.id().equals(payload.path("providerId").asString("")))
                  .findFirst()
                  .map(hotel -> FixtureDelivery.forHotel(hotel.name()))
                  .orElse(FixtureDelivery.NORMAL);
          default -> FixtureDelivery.NORMAL;
        };
    return delivery == FixtureDelivery.SLOW ? List.of(SLOW) : delivery.sendAfter();
  }

  @Override
  public ProducerRecord<String, byte[]> answer(ConsumerRecord<String, byte[]> request) {
    var envelope = read(request);
    if (!isContractRequest(request.topic(), envelope)) {
      LOG.warn("Ignored a message on {} that is not a PMS contract request", request.topic());
      return null;
    }
    var payload = envelope.path("payload");
    if (payload.path("matchMode").asString("").equals(MatchMode.ANY.name())) {
      LOG.warn("Ignored an ANY search: CP does not send one, so the stand-in has no ranking");
      return null;
    }
    var reply = new LinkedHashMap<String, Object>();
    reply.put("messageId", UUID.randomUUID());
    reply.put("correlationId", envelope.path("correlationId").asString());
    reply.put("type", TYPES.get(request.topic()) + "Response");
    reply.put("version", 1);
    reply.put("source", "PMS");
    reply.put("squadCode", SharedCatalogue.REQUESTER);
    reply.put("sentAt", Instant.now().toString());
    try {
      var result = result(request.topic(), payload);
      reply.put("status", "OK");
      reply.put("payload", result);
    } catch (Refusal refusal) {
      reply.put("status", "ERROR");
      reply.put(
          "error",
          Map.of(
              "code",
              refusal.code,
              "message",
              "The synthetic PMS refused this request.",
              "retryable",
              refusal.isRetryable()));
      reply.put("payload", null);
    }
    return new ProducerRecord<>(
        replyTopic(request.topic()), request.key(), JSON.writeValueAsBytes(reply));
  }

  private static JsonNode read(ConsumerRecord<String, byte[]> request) {
    try {
      return request.value() == null ? JSON.missingNode() : JSON.readTree(request.value());
    } catch (JacksonException malformed) {
      return JSON.missingNode();
    }
  }

  private static boolean isContractRequest(String topic, JsonNode envelope) {
    return TYPES.containsKey(topic)
        && envelope.path("type").asString("").equals(TYPES.get(topic) + "Request")
        && envelope.path("version").asInt(0) == 1
        && envelope.path("source").asString("").equals("CP")
        && envelope.path("squadCode").asString("").equals(SharedCatalogue.REQUESTER)
        && envelope.path("replyTo").asString("").equals(replyTopic(topic))
        && !envelope.path("correlationId").asString("").isBlank();
  }

  private static String replyTopic(String topic) {
    return topic.replaceFirst("request$", "response");
  }

  private static Map<String, Object> result(String topic, JsonNode payload) {
    if (!topic.equals(PROVIDERS) && !topic.equals(ROOMS)) {
      var cities = Stream.of(City.values()).map(city -> cityOf(city, true)).toList();
      return Map.of("items", cities);
    }
    var code = payload.path("cityCode").asString("");
    if (code.isEmpty()) throw new Refusal("CITY_REQUIRED");
    var city =
        Stream.of(City.values())
            .filter(known -> known.code.equals(code))
            .findFirst()
            .orElseThrow(() -> missingCity(topic, payload));
    var criteria = criteria(payload);
    if (topic.equals(ROOMS)) return rooms(city, criteria);
    if (criteria.providerId() != null) {
      var hotel = hotel(city, criteria.providerId());
      return page(List.of(details(hotel)), null);
    }
    return search(city, criteria);
  }

  // Contract part 1, sections 3 and 11. A stale link can outlive a city's last listing.
  private static Refusal missingCity(String topic, JsonNode payload) {
    if (topic.equals(PROVIDERS) && !payload.hasNonNull("providerId"))
      return new Refusal("UNKNOWN_CITY");
    if (topic.equals(ROOMS) && payload.hasNonNull("providerId") && payload.hasNonNull("roomId"))
      return new Refusal("ROOM_NOT_FOUND");
    return new Refusal("PROVIDER_NOT_FOUND");
  }

  private static Criteria criteria(JsonNode payload) {
    try {
      var criteria = JSON.treeToValue(payload, Criteria.class);
      if (criteria.isValid()) return criteria;
    } catch (JacksonException unknownValue) {
      // The contract has one code for an unknown value and for a value out of range.
    }
    throw new Refusal("INVALID_FILTER");
  }

  private static Map<String, Object> search(City city, Criteria criteria) {
    if (text(criteria.q()).equals(UNAVAILABLE_TEXT)) throw new Refusal("SEARCH_UNAVAILABLE");
    var matches =
        FixturePmsHotel.in(city)
            .filter(criteria::accepts)
            .filter(hotel -> hotel.rooms().stream().anyMatch(criteria::accepts))
            .map(hotel -> summary(hotel, hotel.rooms().stream().filter(criteria::accepts).toList()))
            .toList();
    return slice(matches, city, criteria);
  }

  private static Map<String, Object> rooms(City city, Criteria criteria) {
    var hotel = hotel(city, criteria.providerId());
    if (hotel.name().equals(FixturePmsHotel.OFFLINE)) throw new Refusal("SEARCH_UNAVAILABLE");
    if (criteria.roomId() == null)
      return slice(
          hotel.rooms().stream().map(room -> listing(hotel, room)).toList(), city, criteria);
    var room =
        hotel.rooms().stream()
            .filter(listed -> hotel.roomId(listed).equals(criteria.roomId()))
            .filter(
                listed ->
                    !(hotel.name().equals(FixturePmsHotel.CHANGING)
                        && listed.equals(hotel.rooms().getLast())))
            .findFirst()
            .orElseThrow(() -> new Refusal("ROOM_NOT_FOUND"));
    var details = listing(hotel, room);
    details.put("description", "Synthetic room for testing.");
    var provider = new LinkedHashMap<String, Object>();
    provider.put("providerId", hotel.id());
    provider.put("name", hotel.name());
    provider.put("category", hotel.category());
    provider.put("logoUrl", null);
    details.put("provider", provider);
    return page(List.of(details), null);
  }

  private static FixturePmsHotel hotel(City city, String id) {
    return FixturePmsHotel.in(city)
        .filter(hotel -> hotel.id().equals(id))
        .filter(hotel -> !hotel.name().equals(FixturePmsHotel.WITHDRAWN))
        .findFirst()
        .orElseThrow(() -> new Refusal("PROVIDER_NOT_FOUND"));
  }

  private static Map<String, Object> slice(
      List<Map<String, Object>> all, City city, Criteria criteria) {
    int start = 0;
    if (criteria.cursor() != null) {
      while (start < all.size() && !criteria.cursor().equals(criteria.cursorAt(city, start)))
        start += criteria.size();
      if (start == 0 || start >= all.size()) throw new Refusal("INVALID_CURSOR");
    }
    int end = Math.min(all.size(), start + criteria.size());
    return page(all.subList(start, end), end < all.size() ? criteria.cursorAt(city, end) : null);
  }

  private static Map<String, Object> page(List<Map<String, Object>> items, String nextCursor) {
    var page = new LinkedHashMap<String, Object>();
    page.put("items", items);
    page.put("nextCursor", nextCursor);
    return page;
  }

  private static Map<String, Object> summary(FixturePmsHotel hotel, List<Room> rooms) {
    var summary = provider(hotel, rooms, branch(hotel));
    summary.put("matchScore", 0);
    return summary;
  }

  private static Map<String, Object> details(FixturePmsHotel hotel) {
    var branch = branch(hotel);
    branch.put("roomCount", hotel.rooms().size());
    var details = provider(hotel, hotel.rooms(), branch);
    details.put("description", "Synthetic hotel for testing.");
    var contact = new LinkedHashMap<String, Object>();
    contact.put("website", null);
    contact.put("phone", null);
    details.put("publicContact", contact);
    return details;
  }

  private static Map<String, Object> provider(
      FixturePmsHotel hotel, List<Room> rooms, Map<String, Object> branch) {
    var amenities = EnumSet.noneOf(Amenity.class);
    rooms.forEach(room -> amenities.addAll(room.amenities()));
    var provider = new LinkedHashMap<String, Object>();
    provider.put("providerId", hotel.id());
    provider.put("name", hotel.name());
    provider.put("category", hotel.category());
    provider.put("logoUrl", null);
    provider.put("branches", List.of(branch));
    provider.put("roomTypes", rooms.stream().map(Room::type).distinct().toList());
    provider.put("amenities", amenities);
    provider.put("availableQuantity", rooms.stream().mapToInt(Room::quantity).sum());
    provider.put(
        "lowestPricePerNight",
        money(rooms.stream().map(Room::price).min(Comparator.naturalOrder()).orElseThrow()));
    provider.put("hasPremiumDiscount", false);
    provider.put(
        "rating",
        Map.of(
            "overallAverage",
            4.5,
            "reviewCount",
            86,
            "asOf",
            Instant.now().toString(),
            "missingSources",
            List.of()));
    provider.put("squadCode", OWNER);
    return provider;
  }

  private static Map<String, Object> listing(FixturePmsHotel hotel, Room room) {
    var listing = new LinkedHashMap<String, Object>();
    listing.put("roomId", hotel.roomId(room));
    listing.put("branch", branch(hotel));
    listing.put("name", room.name());
    listing.put("roomType", room.type());
    listing.put("amenities", room.amenities());
    listing.put("maxGuests", 2);
    listing.put("availableQuantity", room.quantity());
    listing.put("pricePerNight", money(room.price()));
    listing.put("premiumDiscount", null);
    // No photo exists here, so the website shows its missing-photo state.
    listing.put("imageUrls", List.of("https://example.com/rooms/" + hotel.roomId(room) + ".webp"));
    listing.put("squadCode", OWNER);
    return listing;
  }

  private static Map<String, Object> branch(FixturePmsHotel hotel) {
    var branch = new LinkedHashMap<String, Object>();
    branch.put("branchId", hotel.branchId());
    branch.put("name", hotel.name());
    branch.put("address", "1 Example Street, " + hotel.city().label);
    branch.put("city", cityOf(hotel.city(), false));
    return branch;
  }

  private static Map<String, Object> cityOf(City city, boolean withOwner) {
    var result = new LinkedHashMap<String, Object>();
    result.put("cityCode", city.code);
    result.put("name", city.label);
    result.put("countryCode", city.code.substring(0, 2));
    result.put("timeZone", city.timeZone);
    if (withOwner) result.put("squadCode", OWNER);
    return result;
  }

  private static Map<String, String> money(int dollars) {
    return Map.of("currency", "USD", "value", dollars + ".00");
  }

  private static String text(String q) {
    return q == null ? "" : q.strip().toLowerCase(Locale.ROOT);
  }

  /** A test phrase chooses the delivery and then lists the whole city. */
  private static boolean isTestPhrase(String q) {
    return FixtureDelivery.forSearch(q) != FixtureDelivery.NORMAL;
  }
}
