package io.roomscanner.customer.discovery.fixtures;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.roomscanner.customer.discovery.application.SearchProviders.Amenity;
import io.roomscanner.customer.discovery.application.SearchProviders.RoomType;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.web.servlet.function.ServerRequest;
import org.springframework.web.servlet.function.ServerResponse;

/** Test-classpath implementation of the pinned browser room-list and detail operations. */
final class FixtureRoomList {
  private static final Set<String> STAY_PARAMS = Set.of("cityCode", "checkInDate", "checkOutDate");
  private static final String RESOURCE_ID = "(?i)[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}";
  private static final String SEOUL_UNAVAILABLE_ID = "01a1f640-bc00-7cf6-bcad-121d5cd73072";

  private FixtureRoomList() {}

  static ServerResponse list(ServerRequest request, String outageMarket, boolean ranked) {
    return lookup(request, null, outageMarket, ranked);
  }

  static ServerResponse detail(ServerRequest request, String outageMarket, boolean ranked) {
    String roomId = request.pathVariable("roomId");
    return roomId.matches(RESOURCE_ID) ? lookup(request, roomId, outageMarket, ranked) : invalid();
  }

  private static ServerResponse lookup(
      ServerRequest request, String roomId, String outageMarket, boolean ranked) {
    var params = request.params();
    if (params.keySet().stream()
            .anyMatch(
                key ->
                    !STAY_PARAMS.contains(key) && (roomId != null || !key.equals("roomQuantity")))
        || params.values().stream().anyMatch(values -> values.size() != 1)) return invalid();
    String id = request.pathVariable("providerId");
    String cityCode = params.getFirst("cityCode");
    var market = FixtureMarkets.get(cityCode);
    if (!id.matches(RESOURCE_ID) || market == null) return invalid();

    try {
      String arrival = params.getFirst("checkInDate");
      String departure = params.getFirst("checkOutDate");
      if ((arrival == null) != (departure == null)) return invalid();
      LocalDate checkIn = arrival == null ? null : LocalDate.parse(arrival);
      LocalDate checkOut = departure == null ? null : LocalDate.parse(departure);
      if (checkIn != null && !checkOut.isAfter(checkIn)) return invalid();
      String count = params.getFirst("roomQuantity");
      int quantity = count == null ? 1 : Integer.parseInt(count);
      if (quantity < 1) return invalid();

      if (cityCode.equals(outageMarket)
          || ("KR-SEL".equals(cityCode) && SEOUL_UNAVAILABLE_ID.equalsIgnoreCase(id))) {
        return unavailable();
      }
      boolean withinStay = FixtureDiscoveryApplication.withinFixtureWindow(checkIn, checkOut);
      var catalogue =
          FixtureDiscoveryApplication.providers(
              market, withinStay ? checkIn : null, withinStay ? checkOut : null);
      var rankedProviders =
          ranked && cityCode.equals("JP-TYO")
              ? RankedSearchFixture.providers(checkOut)
              : List.<FixtureDiscoveryApplication.Provider>of();
      var provider =
          Stream.concat(catalogue.stream(), rankedProviders.stream())
              .filter(candidate -> candidate.id().equalsIgnoreCase(id))
              .findFirst()
              .orElse(null);
      if (provider == null) return missing();
      boolean hasDates = checkIn != null;
      boolean rankedProvider = rankedProviders.contains(provider);
      if (roomId != null) {
        return provider.rooms().stream()
            .map(
                room ->
                    project(cityCode, provider.id(), room, hasDates, withinStay, rankedProvider))
            .filter(room -> room.roomId().equalsIgnoreCase(roomId))
            .findFirst()
            .map(room -> json(200).body(room))
            .orElseGet(FixtureRoomList::missing);
      }
      var rooms =
          withinStay
              ? provider.rooms().stream()
                  .filter(room -> room.quantity() >= quantity)
                  .map(
                      room ->
                          project(cityCode, provider.id(), room, hasDates, true, rankedProvider))
                  .toList()
              : List.<RoomListing>of();
      return json(200)
          .body(
              Map.of(
                  "providerId",
                  provider.id(),
                  "providerName",
                  provider.name(),
                  "category",
                  provider.category(),
                  "rooms",
                  rooms));
    } catch (DateTimeException | NumberFormatException invalidValue) {
      return invalid();
    }
  }

  static RoomListing project(
      String cityCode,
      String providerId,
      FixtureDiscoveryApplication.Room room,
      boolean hasStay,
      boolean withinStay) {
    return project(cityCode, providerId, room, hasStay, withinStay, false);
  }

  private static RoomListing project(
      String cityCode,
      String providerId,
      FixtureDiscoveryApplication.Room room,
      boolean hasStay,
      boolean withinStay,
      boolean rankedProvider) {
    var branch =
        rankedProvider
            ? RankedSearchFixture.branch(providerId)
            : FixtureBranch.forRoom(cityCode, providerId, room.type());
    // Preserve issued room IDs for existing links. The additional branch needs its own ID.
    String key = providerId + "/" + room.type();
    if (cityCode.equals("JP-CVZ") && providerId.equals(FixtureDiscoveryApplication.ELIGIBLE_ID))
      key += "/" + branch.id();
    String name =
        switch (room.type()) {
          case BUNK_BED -> "Bunk Room";
          case SINGLE_TWIN_BED -> "Twin Room";
          case DOUBLE_BED -> "Double Room";
        };
    return new RoomListing(
        UUID.nameUUIDFromBytes(key.getBytes(StandardCharsets.UTF_8)).toString(),
        branch.id(),
        branch.address(),
        name,
        room.type(),
        hasStay ? "STAY_AVAILABILITY" : "CATALOGUE",
        hasStay ? (withinStay ? room.quantity() : 0) : null,
        hasStay ? null : room.quantity(),
        BigDecimal.valueOf(room.price()),
        room.amenities(),
        List.of(),
        null);
  }

  static ServerResponse unavailable() {
    return error(503, "SERVICE_UNAVAILABLE", "The room catalogue is temporarily unavailable.");
  }

  private static ServerResponse invalid() {
    return error(400, "VALIDATION_FAILED", "Check the selected provider, market and stay.");
  }

  private static ServerResponse missing() {
    return error(404, "NOT_FOUND", "Provider or room not found in this market.");
  }

  private static ServerResponse error(int status, String code, String message) {
    return json(status)
        .body(Map.of("code", code, "message", message, "traceId", UUID.randomUUID()));
  }

  private static ServerResponse.BodyBuilder json(int status) {
    return ServerResponse.status(status)
        .contentType(MediaType.APPLICATION_JSON)
        .cacheControl(CacheControl.noStore());
  }

  record RoomListing(
      String roomId,
      UUID branchId,
      @JsonInclude(JsonInclude.Include.NON_NULL) String branchAddress,
      String roomName,
      RoomType roomType,
      String stockBasis,
      @JsonInclude(JsonInclude.Include.NON_NULL) Integer availableQuantity,
      @JsonInclude(JsonInclude.Include.NON_NULL) Integer listedQuantity,
      BigDecimal pricePerNight,
      Set<Amenity> amenities,
      List<String> images,
      Object discountPolicy) {}
}
