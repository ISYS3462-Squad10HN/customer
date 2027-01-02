package io.roomscanner.customer.discovery.fixtures;

import static java.nio.charset.StandardCharsets.UTF_8;

import io.roomscanner.customer.discovery.application.SearchProviders.Amenity;
import io.roomscanner.customer.discovery.application.SearchProviders.Catalogue;
import io.roomscanner.customer.discovery.application.SearchProviders.Category;
import io.roomscanner.customer.discovery.application.SearchProviders.InvalidSelection;
import io.roomscanner.customer.discovery.application.SearchProviders.InvalidSelection.Reason;
import io.roomscanner.customer.discovery.application.SearchProviders.Match;
import io.roomscanner.customer.discovery.application.SearchProviders.Query;
import io.roomscanner.customer.discovery.application.SearchProviders.RoomType;
import io.roomscanner.customer.discovery.application.SearchProviders.Stay;
import io.roomscanner.customer.discovery.fixtures.FixtureRoomList.RoomListing;
import java.time.Duration;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeoutException;
import java.util.stream.Stream;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.header.Header;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * Answers the published CP–PP search and room messages with synthetic data. It lives on the test
 * classpath, so only the Testing image carries it.
 */
final class FixtureProviderPortal implements FixtureResponder {
  @FunctionalInterface
  private interface Operation {
    Map<String, Object> reply(byte[] request) throws TimeoutException;
  }

  private record Exchange(String replyTopic, Operation operation) {}

  private static final Logger LOG = LoggerFactory.getLogger(FixtureProviderPortal.class);
  private static final JsonMapper JSON = new JsonMapper();
  private static final String SEARCH_REQUEST = "rs.cp.pp.room-search.request";
  private static final String EVENT_REQUEST = "rs.cp.pp.event-suggestion.request";
  private static final String EXACT = "EXACT";
  private static final String INVALID_REQUEST = "ERR_INVALID_REQUEST";
  private static final String INVALID_LOCATION = "ERR_INVALID_LOCATION";

  /** Only markets with synthetic inventory can serve PP rooms and suggestions. */
  private static boolean serves(String code) {
    var market = FixtureMarkets.get(code);
    return market != null && (code.startsWith("JP-") || code.startsWith("KR-"));
  }

  private final Catalogue catalogue;
  private final Map<String, Exchange> exchanges = new HashMap<>();

  FixtureProviderPortal(Catalogue catalogue) {
    this(catalogue, false);
  }

  FixtureProviderPortal(Catalogue catalogue, boolean suggestsForEvents) {
    this.catalogue = catalogue;
    exchanges.put(SEARCH_REQUEST, new Exchange("rs.pp.cp.room-search.reply", this::search));
    exchanges.put(
        "rs.cp.pp.provider-rooms.request",
        new Exchange("rs.pp.cp.provider-rooms.reply", this::rooms));
    if (suggestsForEvents)
      exchanges.put(
          EVENT_REQUEST,
          new Exchange(
              "rs.pp.cp.event-suggestion.reply",
              body ->
                  FixtureEventSuggestions.reply(
                      read(body, FixtureEventSuggestions.Request.class),
                      FixtureProviderPortal::serves)));
  }

  @Override
  public String[] requestTopics() {
    return exchanges.keySet().toArray(String[]::new);
  }

  @Override
  public List<Duration> sendAfter(ConsumerRecord<String, byte[]> request) {
    if (request.topic().equals(EVENT_REQUEST))
      return FixtureEventSuggestions.sendAfter(
          read(request.value(), FixtureEventSuggestions.Request.class));
    return delivery(request).sendAfter();
  }

  private static FixtureDelivery delivery(ConsumerRecord<String, byte[]> request) {
    if (request.topic().equals(SEARCH_REQUEST)) {
      var search = read(request.value(), SearchRequest.class);
      return FixtureDelivery.forSearch(search == null ? null : search.q());
    }
    var rooms = read(request.value(), RoomsRequest.class);
    if (rooms == null || rooms.providerId() == null) return FixtureDelivery.NORMAL;
    return TestingCatalogue.marketsForProvider(rooms.providerId()).stream()
        .flatMap(market -> FixtureDiscoveryApplication.providers(market, null, null).stream())
        .filter(provider -> provider.id().equalsIgnoreCase(rooms.providerId()))
        .findFirst()
        .map(provider -> FixtureDelivery.forHotel(provider.name()))
        .orElse(FixtureDelivery.NORMAL);
  }

  /** Returns null when the provider must stay silent, so CP takes its own timeout path. */
  @Override
  public ProducerRecord<String, byte[]> answer(ConsumerRecord<String, byte[]> request) {
    var exchange = exchanges.get(request.topic());
    Header correlation = request.headers().lastHeader("correlationId");
    Header replyTo = request.headers().lastHeader("replyTo");
    if (exchange == null
        || correlation == null
        || correlation.value() == null
        || replyTo == null
        || replyTo.value() == null
        || !exchange.replyTopic().equals(new String(replyTo.value(), UTF_8))) {
      LOG.warn("Ignored a request on {} without its contract headers", request.topic());
      return null;
    }
    try {
      var answer = exchange.operation().reply(request.value());
      if (answer == null) {
        LOG.warn("Ignored a request on {} that does not match the contract", request.topic());
        return null;
      }
      var body = JSON.writeValueAsBytes(answer);
      var reply = new ProducerRecord<>(exchange.replyTopic(), request.key(), body);
      reply.headers().add("correlationId", correlation.value());
      return reply;
    } catch (TimeoutException outage) {
      LOG.info("Synthetic provider outage on {}", request.topic());
      return null;
    }
  }

  private Map<String, Object> search(byte[] body) throws TimeoutException {
    var request = read(body, SearchRequest.class);
    if (request == null || !(request.matchMode() == null || EXACT.equals(request.matchMode())))
      return searchFailure(null, INVALID_REQUEST);
    var mode = request.matchMode();
    if (!request.isValid()) return searchFailure(mode, INVALID_REQUEST);
    if (!serves(request.cityCode())) return searchFailure(mode, INVALID_LOCATION);
    try {
      var page =
          mode == null
              ? TestingCatalogue.findAny(request.query())
              : catalogue.findExact(request.query());
      var items = page.matches().stream().map(FixtureProviderPortal::item).toList();
      return searchReply(mode, "SUCCESS", items, page.nextCursor());
    } catch (InvalidSelection invalid) {
      return searchFailure(
          mode, invalid.reason() == Reason.CURSOR ? "ERR_INVALID_CURSOR" : INVALID_LOCATION);
    }
  }

  /** Returns null when the body is missing, malformed or a JSON null. */
  private static <T> T read(byte[] body, Class<T> type) {
    if (body == null) return null;
    try {
      return JSON.readValue(body, type);
    } catch (JacksonException malformed) {
      return null;
    }
  }

  private static Map<String, Object> searchFailure(String mode, String code) {
    var reply = searchReply(mode, "FAILURE", List.of(), null);
    reply.put("error", error(code));
    return reply;
  }

  private static Map<String, Object> searchReply(
      String mode, String status, List<Map<String, Object>> items, String nextCursor) {
    var reply = new LinkedHashMap<String, Object>();
    if (mode != null) reply.put("matchMode", mode);
    reply.put("status", status);
    reply.put("items", items);
    reply.put("nextCursor", nextCursor);
    reply.put("hasMore", nextCursor != null);
    return reply;
  }

  private static Map<String, Object> item(Match match) {
    return Map.of(
        "providerId", match.id(),
        "providerName", match.name(),
        "category", match.category(),
        "city", match.city(),
        "country", match.country(),
        "cityCode", match.cityCode(),
        "offeredRoomTypes", match.roomTypes(),
        "amenities", match.amenities(),
        "totalAvailableRooms", match.quantity(),
        "startingPricePerNight", match.fromPrice());
  }

  private Map<String, Object> rooms(byte[] body) {
    var request = read(body, RoomsRequest.class);
    if (request == null || !request.isValid())
      return roomsFailure(request == null ? null : request.providerId());
    var markets =
        request.cityCode() == null
            ? TestingCatalogue.marketsForProvider(request.providerId()).stream()
            : Stream.ofNullable(TestingCatalogue.market(FixtureMarkets.get(request.cityCode())));
    var offers = markets.flatMap(market -> offers(request, market)).toList();
    var rooms = offers.stream().flatMap(offer -> offer.rooms().stream()).toList();
    if (offers.isEmpty() || (request.roomId() != null && rooms.isEmpty())) {
      var notFound = roomsReply("NOT_FOUND", request, List.of());
      notFound.put(
          "error",
          Map.of("errorCode", "ERR_ROOM_NOT_FOUND", "message", "Provider or room not found."));
      return notFound;
    }
    var reply = roomsReply("SUCCESS", request, rooms);
    reply.put("providerName", offers.getFirst().providerName());
    reply.put("category", offers.getFirst().category());
    return reply;
  }

  /** One provider's matching rooms in one market. */
  private record Offer(String providerName, Category category, List<Map<String, Object>> rooms) {}

  private static Stream<Offer> offers(RoomsRequest request, FixtureMarkets market) {
    boolean dated = request.checkInDate() != null;
    boolean open =
        TestingCatalogue.withinFixtureWindow(request.checkInDate(), request.checkOutDate());
    var providers =
        FixtureDiscoveryApplication.providers(
            market, open ? request.checkInDate() : null, open ? request.checkOutDate() : null);
    return providers.stream()
        .filter(provider -> provider.id().equalsIgnoreCase(request.providerId()))
        .map(
            provider ->
                new Offer(
                    provider.name(),
                    provider.category(),
                    provider.rooms().stream()
                        .filter(room -> request.wants(room.quantity(), open))
                        .map(
                            room ->
                                FixtureRoomList.project(
                                    market.code(), provider.id(), room, dated, open))
                        .filter(room -> request.matches(room.roomId()))
                        .map(FixtureProviderPortal::room)
                        .toList()));
  }

  private static Map<String, Object> roomsFailure(String providerId) {
    var reply = new LinkedHashMap<String, Object>();
    reply.put("status", "FAILURE");
    // The contract requires a value here even when the request had none.
    reply.put("providerId", providerId == null ? "unknown" : providerId);
    reply.put("rooms", List.of());
    reply.put("error", error(INVALID_REQUEST));
    return reply;
  }

  private static Map<String, Object> roomsReply(
      String status, RoomsRequest request, List<Map<String, Object>> rooms) {
    var reply = new LinkedHashMap<String, Object>();
    reply.put("status", status);
    reply.put("providerId", request.providerId());
    if (request.cityCode() != null) reply.put("cityCode", request.cityCode());
    reply.put("rooms", rooms);
    return reply;
  }

  private static Map<String, Object> room(RoomListing listing) {
    boolean dated = listing.availableQuantity() != null;
    var room = new LinkedHashMap<String, Object>();
    room.put("roomId", listing.roomId());
    room.put("branchId", listing.branchId());
    if (listing.branchAddress() != null) room.put("branchAddress", listing.branchAddress());
    room.put("roomName", listing.roomName());
    room.put("roomType", listing.roomType());
    room.put("availableQuantity", dated ? listing.availableQuantity() : listing.listedQuantity());
    room.put("pricePerNight", listing.pricePerNight());
    room.put("amenities", listing.amenities());
    room.put("images", listing.images());
    // Without dates there is no price to discount yet, and CP refuses a policy there.
    room.put("discountPolicy", dated ? FixtureQuote.discountPolicy(listing.roomType()) : null);
    return room;
  }

  private static Map<String, Object> error(String code) {
    return Map.of("errorCode", code, "message", "Synthetic provider rejected the request.");
  }

  private record SearchRequest(
      String matchMode,
      String q,
      String city,
      String country,
      String cityCode,
      Set<RoomType> roomTypes,
      Set<Category> categories,
      Set<Amenity> amenities,
      LocalDate checkInDate,
      LocalDate checkOutDate,
      Integer roomQuantity,
      Integer adults,
      Integer children,
      String cursor,
      int limit) {
    boolean isValid() {
      return city != null
          && country != null
          && cityCode != null
          && limit >= 1
          && limit <= 50
          && isValidStay(checkInDate, checkOutDate);
    }

    Query query() {
      // A test phrase picks the delivery. The search itself then covers the whole city.
      boolean isTestPhrase = FixtureDelivery.forSearch(q) != FixtureDelivery.NORMAL;
      return new Query(
          city,
          country,
          cityCode,
          q == null || isTestPhrase ? null : q.strip(),
          orEmpty(categories),
          orEmpty(roomTypes),
          orEmpty(amenities),
          limit,
          new Stay(checkInDate, checkOutDate, roomQuantity, adults, children),
          cursor);
    }
  }

  private record RoomsRequest(
      String providerId,
      String cityCode,
      String roomId,
      LocalDate checkInDate,
      LocalDate checkOutDate,
      Integer roomQuantity) {
    // The published cityCode is optional; scoped lookups preserve it on the reply.
    boolean isValid() {
      return providerId != null
          && isValidStay(checkInDate, checkOutDate)
          && (roomQuantity == null || roomQuantity > 0);
    }

    // A direct room lookup still reports a sold-out room. A list omits it.
    boolean wants(int quantity, boolean open) {
      return roomId != null || (open && quantity >= (roomQuantity == null ? 1 : roomQuantity));
    }

    boolean matches(String id) {
      return roomId == null || roomId.equalsIgnoreCase(id);
    }
  }

  private static boolean isValidStay(LocalDate arrival, LocalDate departure) {
    return (arrival == null) == (departure == null)
        && (arrival == null || departure.isAfter(arrival));
  }

  private static <T> Set<T> orEmpty(Set<T> values) {
    return values == null ? Set.of() : values;
  }
}
