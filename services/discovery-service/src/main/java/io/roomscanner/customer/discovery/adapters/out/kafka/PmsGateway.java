package io.roomscanner.customer.discovery.adapters.out.kafka;

import io.roomscanner.customer.discovery.adapters.out.pms.CityListCodec;
import io.roomscanner.customer.discovery.application.RoomLookup;
import io.roomscanner.customer.discovery.application.RoomLookup.InvalidReply;
import io.roomscanner.customer.discovery.application.RoomLookup.Room;
import io.roomscanner.customer.discovery.application.SearchProviders.*;
import io.roomscanner.customer.discovery.application.SharedCatalogue;
import io.roomscanner.customer.discovery.application.SharedCatalogue.*;
import java.math.BigDecimal;
import java.net.URI;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.TimeoutException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** PMS Part 1, proposed 0.2. Each controller lookup uses one instance and one deadline. */
final class PmsGateway implements Gateway {
  interface Wire {
    byte[] call(String topic, String response, String id, String key, byte[] data, long deadline)
        throws TimeoutException;
  }

  // Preserve the exact lexical numeric precision through contract validation.
  static final JsonMapper REPLY_JSON =
      ProviderCatalogue.JSON
          .rebuild()
          .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
          .build();

  private final Wire wire;
  private final CityListCodec cities = new CityListCodec();
  private final long deadline = System.nanoTime() + 1_850_000_000L;

  PmsGateway(Wire wire) {
    this.wire = wire;
  }

  private static void require(boolean ok) {
    if (!ok) throw new InvalidReply();
  }

  private static String text(JsonNode item, String name) {
    var n = item.path(name);
    require(n.isString() && !n.asString().isBlank());
    return n.asString();
  }

  private static int quantity(JsonNode row) {
    var value = row.path("availableQuantity");
    require(value.isIntegralNumber() && value.canConvertToInt() && value.asInt() >= 0);
    return value.asInt();
  }

  private static BigDecimal price(JsonNode m) {
    String value = text(m, "value");
    require("USD".equals(text(m, "currency")) && value.matches("[0-9]+[.][0-9]{2}"));
    return new BigDecimal(value);
  }

  private static JsonNode array(JsonNode item, String name) {
    var a = item.path(name);
    require(a.isArray());
    return a;
  }

  private static Set<Amenity> amenities(JsonNode item) {
    var values = EnumSet.noneOf(Amenity.class);
    for (var n : array(item, "amenities")) {
      require(n.isString());
      switch (n.asString()) {
        case "DISABLED_FACILITIES",
            "PRIVATE_BATHROOM",
            "AIR_CONDITIONING" -> {} // No CP counterpart
        default -> require(values.add(Amenity.valueOf(n.asString())));
      }
    }
    return values;
  }

  private static String owner(String city) {
    String squad = SharedCatalogue.owner(city);
    require(squad != null);
    return squad;
  }

  private static Branch branch(JsonNode row, String city) {
    require(city.equals(text(row.path("city"), "cityCode")));
    return new Branch(ProviderRooms.uuid(text(row, "branchId")), city);
  }

  private static List<Branch> branches(JsonNode row, String city) {
    List<Branch> result = new ArrayList<>();
    Set<UUID> ids = new HashSet<>();
    for (var b : array(row, "branches")) {
      var entry = branch(b, city);
      require(ids.add(entry.id()));
      result.add(entry);
    }
    require(!result.isEmpty());
    return result;
  }

  private static String next(JsonNode payload) {
    var value = payload.path("nextCursor");
    require(value.isNull() || value.isString());
    return value.isNull() ? null : text(payload, "nextCursor");
  }

  @Override
  public List<Market> cities(String requester) throws TimeoutException {
    require(SharedCatalogue.REQUESTER.equals(requester));
    var id = UUID.randomUUID();
    try {
      var raw =
          wire.call(
              "pms.search.cities.request",
              "pms.search.cities.response",
              id.toString(),
              requester,
              cities.request(UUID.randomUUID(), id, Instant.now(), 1),
              deadline);
      var result = cities.read(raw, id);
      Set<String> codes = new HashSet<>();
      for (var market : result)
        require(owner(market.cityCode()).equals(market.owner()) && codes.add(market.cityCode()));
      return result;
    } catch (RuntimeException malformed) {
      throw new InvalidReply();
    }
  }

  private Optional<JsonNode> fetch(
      String requester, String city, String provider, Map<String, Object> args)
      throws TimeoutException {
    require(SharedCatalogue.REQUESTER.equals(requester));
    owner(city);
    boolean rooms = provider != null;
    String prefix = rooms ? "pms.search.rooms" : "pms.search.providers";
    String type = rooms ? "RoomListings" : "ProviderSearch";
    String id = UUID.randomUUID().toString();
    args.put("cityCode", city);
    var envelope =
        Map.of(
            "messageId",
            UUID.randomUUID().toString(),
            "correlationId",
            id,
            "type",
            type + "Request",
            "source",
            "CP",
            "version",
            1,
            "squadCode",
            requester,
            "replyTo",
            prefix + ".response",
            "attempt",
            1,
            "sentAt",
            Instant.now().toString(),
            "payload",
            args);
    var raw =
        wire.call(
            prefix + ".request",
            prefix + ".response",
            id,
            rooms ? provider : city,
            ProviderCatalogue.JSON.writeValueAsBytes(envelope),
            deadline);
    var reply = REPLY_JSON.readTree(raw);
    ProviderRooms.uuid(text(reply, "messageId"));
    Instant.parse(text(reply, "sentAt"));
    require(
        id.equals(text(reply, "correlationId"))
            && requester.equals(text(reply, "squadCode"))
            && "PMS".equals(text(reply, "source"))
            && reply.path("version").isInt()
            && reply.get("version").asInt() == 1
            && (type + "Response").equals(text(reply, "type")));
    if ("ERROR".equals(text(reply, "status"))) {
      var err = reply.path("error");
      require(reply.path("payload").isNull() && err.path("retryable").isBoolean());
      text(err, "message");
      if (err.path("retryable").asBoolean()) throw new TimeoutException();
      String code = text(err, "code");
      if ("INVALID_CURSOR".equals(code)
          && !args.containsKey("providerId")
          && args.containsKey("cursor")) throw new InvalidSelection(InvalidSelection.Reason.CURSOR);
      if ("UNKNOWN_CITY".equals(code) && !args.containsKey("providerId"))
        throw new InvalidSelection(InvalidSelection.Reason.LOCATION);
      if (("PROVIDER_NOT_FOUND".equals(code) && args.containsKey("providerId"))
          || ("ROOM_NOT_FOUND".equals(code) && args.containsKey("roomId"))) return Optional.empty();
      throw new InvalidReply();
    }
    require("OK".equals(text(reply, "status")) && !reply.has("error"));
    var payload = reply.path("payload");
    array(payload, "items");
    next(payload);
    return Optional.of(payload);
  }

  @Override
  public Batch<Match> search(String requester, Mode mode, Query q) throws TimeoutException {
    try {
      var args = new LinkedHashMap<String, Object>();
      args.put("matchMode", mode);
      args.put("limit", q.limit());
      if (q.cursor() != null) args.put("cursor", q.cursor());
      if (q.providerName() != null && !q.providerName().isBlank()) {
        var term = q.providerName().strip();
        if (term.length() > 100)
          throw new IllegalArgumentException("PMS query exceeds 100 characters");
        args.put("q", term);
      }
      if (!q.categories().isEmpty()) args.put("providerCategories", q.categories());
      if (!q.roomTypes().isEmpty()) args.put("roomTypes", q.roomTypes());
      if (!q.amenities().isEmpty()) args.put("amenities", q.amenities());
      var data = fetch(requester, q.cityCode(), null, args).orElseThrow();
      List<Owned<Match>> rows = new ArrayList<>();
      for (var item : data.get("items")) {
        branches(item, q.cityCode());
        String squad = text(item, "squadCode");
        require(
            owner(q.cityCode()).equals(squad)
                && item.path("hasPremiumDiscount").isBoolean()
                && !item.get("hasPremiumDiscount").asBoolean());
        var types = EnumSet.noneOf(RoomType.class);
        for (var t : array(item, "roomTypes"))
          require(t.isString() && types.add(RoomType.valueOf(t.asString())));
        String provider = text(item, "providerId");
        ProviderRooms.uuid(provider);
        rows.add(
            new Owned<>(
                squad,
                new Match(
                    provider,
                    text(item, "name"),
                    Category.valueOf(text(item, "category")),
                    q.city(),
                    q.country(),
                    q.cityCode(),
                    types,
                    amenities(item),
                    StockBasis.CATALOGUE,
                    quantity(item),
                    price(item.path("lowestPricePerNight")),
                    PmsProviderRating.read(item.path("rating")))));
      }
      return new Batch<>(rows, next(data));
    } catch (InvalidSelection ex) {
      throw ex;
    } catch (RuntimeException ex) {
      throw new InvalidReply();
    }
  }

  @Override
  public Optional<Provider> provider(String requester, String city, UUID id)
      throws TimeoutException {
    try {
      var args = new LinkedHashMap<String, Object>();
      args.put("providerId", id);
      return fetch(requester, city, null, args)
          .map(
              data -> {
                require(next(data) == null && data.get("items").size() == 1);
                var row = data.get("items").get(0);
                require(
                    id.equals(ProviderRooms.uuid(text(row, "providerId")))
                        && owner(city).equals(text(row, "squadCode")));
                return new Provider(
                    owner(city),
                    id,
                    city,
                    text(row, "name"),
                    Category.valueOf(text(row, "category")),
                    branches(row, city),
                    PmsProviderRating.read(row.path("rating")));
              });
    } catch (InvalidSelection ex) {
      throw ex;
    } catch (RuntimeException ex) {
      throw new InvalidReply();
    }
  }

  @Override
  public Optional<Batch<Room>> rooms(Rooms q) throws TimeoutException {
    try {
      var args = new LinkedHashMap<String, Object>();
      args.put("providerId", q.providerId());
      if (q.roomId() != null) args.put("roomId", q.roomId());
      else {
        args.put("limit", q.limit());
        if (q.cursor() != null) args.put("cursor", q.cursor());
      }
      return fetch(q.requester(), q.cityCode(), q.providerId().toString(), args)
          .map(
              data -> {
                List<Owned<Room>> rows = new ArrayList<>();
                for (var item : data.get("items")) {
                  var b = item.path("branch");
                  require(
                      item.path("premiumDiscount").isNull()
                          && owner(q.cityCode()).equals(text(item, "squadCode")));
                  var images = new ArrayList<URI>();
                  for (var image : array(item, "imageUrls")) {
                    require(image.isString());
                    images.add(URI.create(image.asString()));
                  }
                  rows.add(
                      new Owned<>(
                          text(item, "squadCode"),
                          new Room(
                              ProviderRooms.uuid(text(item, "roomId")),
                              branch(b, q.cityCode()).id(),
                              b.hasNonNull("address") ? text(b, "address") : null,
                              text(item, "name"),
                              RoomType.valueOf(text(item, "roomType")),
                              RoomLookup.Basis.CATALOGUE,
                              quantity(item),
                              price(item.path("pricePerNight")),
                              amenities(item),
                              images,
                              null)));
                }
                return new Batch<>(rows, next(data));
              });
    } catch (InvalidSelection ex) {
      throw ex;
    } catch (RuntimeException ex) {
      throw new InvalidReply();
    }
  }
}
