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
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.web.servlet.function.ServerRequest;
import org.springframework.web.servlet.function.ServerResponse;

/** Test-classpath implementation of the pinned browser room-list and detail operations. */
final class FixtureRoomList {
  private static final String RESOURCE_ID = "(?i)[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}";
  private static final String SEOUL_UNAVAILABLE_ID = "01a1f640-bc00-7cf6-bcad-121d5cd73072";

  private FixtureRoomList() {}

  static ServerResponse list(ServerRequest request) {
    return lookup(request, null);
  }

  static ServerResponse detail(ServerRequest request) {
    String roomId = request.pathVariable("roomId");
    return roomId.matches(RESOURCE_ID) ? lookup(request, roomId) : invalid();
  }

  private static ServerResponse lookup(ServerRequest request, String roomId) {
    var params = request.params();
    Set<String> allowedParams =
        roomId == null
            ? Set.of(
                "cityCode", "checkInDate", "checkOutDate", "roomQuantity", "adults", "children")
            : Set.of(
                "cityCode",
                "checkInDate",
                "checkOutDate",
                "branchId",
                "roomQuantity",
                "adults",
                "children");
    if (params.keySet().stream().anyMatch(key -> !allowedParams.contains(key))
        || params.values().stream().anyMatch(values -> values.size() != 1)) return invalid();
    String id = request.pathVariable("providerId");
    String cityCode = params.getFirst("cityCode");
    String expectedBranchId = params.getFirst("branchId");
    var market = FixtureMarkets.get(cityCode);
    if (!id.matches(RESOURCE_ID)
        || market == null
        || (roomId != null && expectedBranchId != null && !expectedBranchId.matches(RESOURCE_ID)))
      return invalid();

    try {
      String arrival = params.getFirst("checkInDate");
      String departure = params.getFirst("checkOutDate");
      if ((arrival == null) != (departure == null)) return invalid();
      LocalDate checkIn = arrival == null ? null : LocalDate.parse(arrival);
      LocalDate checkOut = departure == null ? null : LocalDate.parse(departure);
      if (checkIn != null && !checkOut.isAfter(checkIn)) return invalid();
      int quantity = optionalInteger(params.getFirst("roomQuantity"), 1, 20, 1);
      int adults = optionalInteger(params.getFirst("adults"), 1, 30, 0);
      int children = optionalInteger(params.getFirst("children"), 0, 30, 0);
      int guests = adults + children;

      if ("KR-SEL".equals(cityCode) && SEOUL_UNAVAILABLE_ID.equalsIgnoreCase(id)) {
        return error(503, "SERVICE_UNAVAILABLE", "The room catalogue is temporarily unavailable.");
      }
      var provider =
          FixtureDiscoveryApplication.providers(market).stream()
              .filter(candidate -> candidate.id().equalsIgnoreCase(id))
              .findFirst()
              .orElse(null);
      if (provider == null) return missing();
      boolean withinStay = FixtureDiscoveryApplication.withinFixtureWindow(checkIn, checkOut);
      boolean hasDates = checkIn != null;
      if (roomId != null) {
        return provider.rooms().stream()
            .filter(
                room -> hasDates || FixtureDiscoveryApplication.fitsParty(room, quantity, guests))
            .map(room -> project(provider.id(), room, hasDates, withinStay, quantity, guests))
            .filter(
                room ->
                    room.roomId().equalsIgnoreCase(roomId)
                        && (expectedBranchId == null
                            || room.branchId().equalsIgnoreCase(expectedBranchId)))
            .findFirst()
            .map(room -> json(200).body(room))
            .orElseGet(FixtureRoomList::missing);
      }
      var rooms =
          withinStay
              ? provider.rooms().stream()
                  .filter(
                      room ->
                          room.quantity() >= quantity
                              && FixtureDiscoveryApplication.fitsParty(room, quantity, guests))
                  .map(room -> project(provider.id(), room, hasDates, true, quantity, guests))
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

  private static RoomListing project(
      String providerId,
      FixtureDiscoveryApplication.Room room,
      boolean hasStay,
      boolean withinStay,
      int requestedRooms,
      int requestedGuests) {
    String key = providerId + "/" + room.branchKey() + "/" + room.type();
    String name =
        switch (room.type()) {
          case BUNK_BED -> "Bunk Room";
          case SINGLE_TWIN_BED -> "Twin Room";
          case DOUBLE_BED -> "Double Room";
        };
    return new RoomListing(
        UUID.nameUUIDFromBytes(key.getBytes(StandardCharsets.UTF_8)).toString(),
        branchId(providerId, room.branchKey()),
        room.branchAddress(),
        name,
        room.type(),
        hasStay ? "STAY_AVAILABILITY" : "CATALOGUE",
        hasStay
            ? (withinStay
                    && room.quantity() >= requestedRooms
                    && FixtureDiscoveryApplication.fitsParty(room, requestedRooms, requestedGuests)
                ? room.quantity()
                : 0)
            : null,
        hasStay ? null : room.quantity(),
        BigDecimal.valueOf(room.price()),
        room.amenities(),
        List.of(),
        null);
  }

  private static String branchId(String providerId, String branchKey) {
    return UUID.nameUUIDFromBytes((providerId + "/" + branchKey).getBytes(StandardCharsets.UTF_8))
        .toString();
  }

  private static int optionalInteger(String raw, int min, int max, int defaultValue) {
    if (raw == null) return defaultValue;
    int value = Integer.parseInt(raw);
    if (value < min || value > max) throw new NumberFormatException("Out of range");
    return value;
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
      String branchId,
      String branchAddress,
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
