package io.roomscanner.customer.discovery.adapters.out.kafka;

import static org.assertj.core.api.Assertions.*;

import io.roomscanner.customer.discovery.application.*;
import io.roomscanner.customer.discovery.application.RoomLookup.*;
import io.roomscanner.customer.discovery.application.SearchProviders.*;
import io.roomscanner.customer.discovery.application.SharedCatalogue.*;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

class PmsGatewayTest {
  private static final String CP = "SQUAD-10", OWNER = "SQUAD-9", CITY = "VN-HAN";
  private static final UUID BRANCH = UUID.randomUUID(),
      ID = UUID.randomUUID(),
      ROOM = UUID.randomUUID();
  private static final Map<String, String> MONEY = Map.of("currency", "USD", "value", "54.80");
  private final Map<String, Object> city =
      new HashMap<>(
          Map.of(
              "cityCode",
              CITY,
              "name",
              "Hanoi",
              "countryCode",
              "VN",
              "timeZone",
              "Asia/Ho_Chi_Minh",
              "squadCode",
              OWNER));
  private final Map<String, Object> branch =
      new HashMap<>(
          Map.of("city", city, "branchId", BRANCH, "name", "West", "address", "River Street"));
  private final Map<String, Object> hotel =
      new HashMap<>(
          Map.of(
              "providerId",
              ID,
              "squadCode",
              OWNER,
              "name",
              "Hotel",
              "branches",
              List.of(branch),
              "category",
              "HOTEL",
              "roomTypes",
              List.of("DOUBLE_BED"),
              "amenities",
              List.of("FREE_WIFI", "AIR_CONDITIONING"),
              "availableQuantity",
              2,
              "lowestPricePerNight",
              MONEY,
              "hasPremiumDiscount",
              false));
  private final Map<String, Object> room =
      new HashMap<>(
          Map.of(
              "roomId",
              ROOM,
              "squadCode",
              OWNER,
              "branch",
              branch,
              "name",
              "Suite",
              "roomType",
              "DOUBLE_BED",
              "amenities",
              List.of("FREE_WIFI"),
              "availableQuantity",
              2,
              "pricePerNight",
              MONEY,
              "imageUrls",
              List.of("https://example.org/photo.jpg"),
              "maxGuests",
              3));
  private final List<JsonNode> requests = new ArrayList<>();
  private String error;
  private boolean noCursor;
  private final PmsGateway gateway = new PmsGateway(this::reply);
  private final Selection selection = new Selection(CITY, ID, null, null, 1);
  private final Query query =
      new Query(
          "Hanoi",
          "VN",
          CITY,
          "Lotus",
          Set.of(Category.HOTEL),
          Set.of(RoomType.DOUBLE_BED),
          Set.of(Amenity.FREE_WIFI),
          10,
          new Stay(LocalDate.now(), LocalDate.now().plusDays(2), 1, 2, 0),
          null);

  private byte[] reply(
      String request, String response, String correlation, String key, byte[] data, long deadline) {
    var json = ProviderCatalogue.JSON;
    var req = json.readTree(data);
    var args = req.get("payload");
    requests.add(args);
    assertThat(req.get("correlationId").asString()).isEqualTo(correlation);
    assertThat(req.get("replyTo").asString()).isEqualTo(response);
    assertThat(req.get("squadCode").asString()).isEqualTo(CP);
    assertThat(req.get("attempt").asInt()).isOne();
    assertThat(args.has("checkInDate") || args.has("checkIn") || args.has("adults")).isFalse();
    var result =
        new HashMap<String, Object>(
            Map.of(
                "version",
                1,
                "source",
                "PMS",
                "messageId",
                UUID.randomUUID(),
                "sentAt",
                Instant.now().toString(),
                "correlationId",
                correlation,
                "squadCode",
                CP,
                "status",
                "OK",
                "type",
                req.get("type").asString().replace("Request", "Response")));
    var payload = new HashMap<String, Object>();
    if (request.equals("pms.search.cities.request")) {
      assertThat(key).isEqualTo(CP);
      payload.put("items", List.of(city));
    } else {
      boolean rooms = request.equals("pms.search.rooms.request");
      assertThat(key).isEqualTo(rooms ? ID.toString() : CITY);
      assertThat(args.get("cityCode").asString()).isEqualTo(CITY);
      if (!noCursor) payload.put("nextCursor", null);
      room.put("premiumDiscount", null);
      payload.put("items", List.of(rooms ? room : hotel));
    }
    result.put("payload", payload);
    if (error != null) {
      result.put("status", "ERROR");
      result.put("payload", null);
      result.put(
          "error",
          Map.of(
              "code", error, "message", "Test", "retryable", error.equals("SEARCH_UNAVAILABLE")));
    }
    return json.writeValueAsBytes(result);
  }

  @Test
  void coldLinkResolvesMarketProviderAndBranchBeforeListing() throws Exception {
    var catalogue = new SharedCatalogue(gateway);
    var detail = catalogue.detail(selection, ROOM).orElseThrow();
    assertThat(detail.room().basis()).isEqualTo(Basis.CATALOGUE);
    assertThat(detail.room().pricePerNight()).isEqualByComparingTo("54.80");
    assertThat(requests).hasSize(3);
    assertThat(requests.getLast().get("roomId").asString()).isEqualTo(ROOM.toString());
    assertThat(catalogue.list(selection).orElseThrow().rooms()).containsExactly(detail.room());
    assertThat(requests.getLast().has("roomId")).isFalse();
  }

  @Test
  void pmsAggregateFlowsThroughSearchAndColdHotelListingsWithoutAnotherExchange() throws Exception {
    hotel.put(
        "rating",
        Map.of(
            "overallAverage",
            new BigDecimal("4.5"),
            "reviewCount",
            40,
            "asOf",
            "2027-01-01T01:30:00Z",
            "missingSources",
            List.of(CP)));
    var catalogue = new SharedCatalogue(gateway);
    var expected =
        new ProviderRating(new BigDecimal("4.5"), 40L, "2027-01-01T01:30:00Z", List.of(CP));

    assertThat(catalogue.findExact(query).matches().getFirst().rating()).isEqualTo(expected);
    var listing = new RoomLookup(catalogue).list(selection).orElseThrow();
    assertThat(listing.rating()).isEqualTo(expected);
    assertThat(listing.rooms()).extracting(Room::roomId).containsExactly(ROOM);
    assertThat(requests).hasSize(5);
    assertThat(requests.get(3).path("providerId").asString()).isEqualTo(ID.toString());
  }

  @Test
  void malformedRatingDoesNotHideValidSearchOrHotelListings() throws Exception {
    hotel.put("rating", Map.of("overallAverage", "unrecognized"));
    var catalogue = new SharedCatalogue(gateway);
    var search = catalogue.findExact(query).matches().getFirst();
    assertThat(search.id()).isEqualTo(ID.toString());
    assertThat(search.rating()).isNull();
    var hotelListing = new RoomLookup(catalogue).list(selection).orElseThrow();
    assertThat(hotelListing.rating()).isNull();
    assertThat(hotelListing.rooms()).extracting(Room::roomId).containsExactly(ROOM);
  }

  @Test
  void sharedSearchUsesTheRegisteredOwnerAndNoStay() throws Exception {
    var page = new SharedCatalogue(gateway).search(query, Mode.ANY);
    assertThat(page.matches().getFirst().amenities()).containsExactly(Amenity.FREE_WIFI);
    assertThat(requests.getLast().get("matchMode").asString()).isEqualTo("ANY");
    assertThat(requests.getLast().get("providerCategories").get(0).asString()).isEqualTo("HOTEL");
    assertThat(new SharedCatalogue(gateway).findExact(query).matches()).hasSize(1);
    assertThat(requests.getLast().get("matchMode").asString()).isEqualTo("ALL");
  }

  @Test
  void refusesMissingCursorForeignOwnerOrBadMoney() {
    noCursor = true;
    assertThatThrownBy(() -> gateway.provider(CP, CITY, ID)).isInstanceOf(InvalidReply.class);
    noCursor = false;
    hotel.put("lowestPricePerNight", Map.of("currency", "USD", "value", "5.123"));
    assertThatThrownBy(() -> gateway.search(CP, Mode.ALL, query)).isInstanceOf(InvalidReply.class);
    room.put("squadCode", "SQUAD-4");
    assertThatThrownBy(() -> gateway.rooms(new Rooms(CP, CITY, ID, ROOM, 1, null)))
        .isInstanceOf(InvalidReply.class);
    city.put("squadCode", "SQUAD-4");
    assertThatThrownBy(() -> gateway.cities(CP)).isInstanceOf(InvalidReply.class);
  }

  @Test
  void missingIsScopedAndOutageIsNeverEmpty() throws Exception {
    error = "PROVIDER_NOT_FOUND";
    assertThat(gateway.provider(CP, CITY, ID)).isEmpty();
    error = "ROOM_NOT_FOUND";
    assertThat(gateway.rooms(new Rooms(CP, CITY, ID, ROOM, 1, null))).isEmpty();
    assertThatThrownBy(() -> gateway.provider(CP, CITY, ID)).isInstanceOf(InvalidReply.class);
    error = "SEARCH_UNAVAILABLE";
    assertThatThrownBy(() -> gateway.provider(CP, CITY, ID)).isInstanceOf(TimeoutException.class);
  }

  @Test
  void onlyProviderSearchWithCursorAcceptsInvalidCursor() {
    error = "INVALID_CURSOR";
    var next =
        new Query(
            query.city(),
            query.country(),
            query.cityCode(),
            query.providerName(),
            query.categories(),
            query.roomTypes(),
            query.amenities(),
            query.limit(),
            query.stay(),
            "browser-cursor");
    assertThatThrownBy(() -> gateway.search(CP, Mode.ALL, next))
        .isInstanceOf(InvalidSelection.class)
        .hasMessage("CURSOR");
    assertThatThrownBy(() -> gateway.search(CP, Mode.ALL, query)).isInstanceOf(InvalidReply.class);
    assertThatThrownBy(() -> gateway.provider(CP, CITY, ID)).isInstanceOf(InvalidReply.class);
    assertThatThrownBy(() -> gateway.rooms(new Rooms(CP, CITY, ID, null, 50, null)))
        .isInstanceOf(InvalidReply.class);
    assertThatThrownBy(() -> gateway.rooms(new Rooms(CP, CITY, ID, null, 50, "internal-cursor")))
        .isInstanceOf(InvalidReply.class);
    assertThatThrownBy(() -> gateway.rooms(new Rooms(CP, CITY, ID, ROOM, 1, null)))
        .isInstanceOf(InvalidReply.class);
  }

  @Test
  void onlyProviderSearchAcceptsUnknownCity() {
    error = "UNKNOWN_CITY";
    assertThatThrownBy(() -> gateway.search(CP, Mode.ALL, query))
        .isInstanceOf(InvalidSelection.class)
        .hasMessage("LOCATION");
    assertThatThrownBy(() -> gateway.provider(CP, CITY, ID)).isInstanceOf(InvalidReply.class);
    assertThatThrownBy(() -> gateway.rooms(new Rooms(CP, CITY, ID, null, 1, null)))
        .isInstanceOf(InvalidReply.class);
    assertThatThrownBy(() -> gateway.rooms(new Rooms(CP, CITY, ID, ROOM, 1, null)))
        .isInstanceOf(InvalidReply.class);
  }
}
