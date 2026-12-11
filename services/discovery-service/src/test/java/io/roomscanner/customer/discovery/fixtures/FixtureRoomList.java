package io.roomscanner.customer.discovery.fixtures;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.roomscanner.customer.discovery.application.SearchProviders.Amenity;
import io.roomscanner.customer.discovery.application.SearchProviders.Category;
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

/** Test-classpath implementation of the pinned browser room-list operation. */
final class FixtureRoomList {
  private static final Set<String> LOOKUP_PARAMS =
      Set.of("cityCode", "checkInDate", "checkOutDate", "roomQuantity");
  private static final String SEOUL_UNAVAILABLE_ID = "01a1f640-bc00-7cf6-bcad-121d5cd73072";

  private FixtureRoomList() {}

  static ServerResponse list(ServerRequest request) {
    var params = request.params();
    if (!LOOKUP_PARAMS.containsAll(params.keySet())
        || params.values().stream().anyMatch(values -> values.size() != 1)) return invalid();
    String id = request.pathVariable("providerId");
    String cityCode = params.getFirst("cityCode");
    if (!id.matches("(?i)[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}")
        || (!"JP-TYO".equals(cityCode) && !"KR-SEL".equals(cityCode))) return invalid();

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

      if ("KR-SEL".equals(cityCode)) {
        return SEOUL_UNAVAILABLE_ID.equalsIgnoreCase(id)
            ? error(503, "SERVICE_UNAVAILABLE", "The room catalogue is temporarily unavailable.")
            : missing();
      }
      var provider = FixtureDiscoveryApplication.tokyoProvider(id).orElse(null);
      if (provider == null) return missing();
      var rooms =
          FixtureDiscoveryApplication.withinFixtureWindow(checkIn, checkOut)
              ? provider.rooms().stream()
                  .filter(room -> room.quantity() >= quantity)
                  .map(room -> project(provider.id(), room, checkIn != null))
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
                  Category.HOTEL,
                  "rooms",
                  rooms));
    } catch (DateTimeException | NumberFormatException invalidValue) {
      return invalid();
    }
  }

  private static RoomListing project(
      String providerId, FixtureDiscoveryApplication.Room room, boolean hasStay) {
    String key = providerId + "/" + room.type();
    String name =
        switch (room.type()) {
          case BUNK_BED -> "Bunk Room";
          case SINGLE_TWIN_BED -> "Twin Room";
          case DOUBLE_BED -> "Double Room";
        };
    return new RoomListing(
        UUID.nameUUIDFromBytes(key.getBytes(StandardCharsets.UTF_8)).toString(),
        name,
        room.type(),
        hasStay ? "STAY_AVAILABILITY" : "CATALOGUE",
        hasStay ? room.quantity() : null,
        hasStay ? null : room.quantity(),
        BigDecimal.valueOf(room.price()),
        room.amenities(),
        List.of(),
        null);
  }

  private static ServerResponse invalid() {
    return error(400, "VALIDATION_FAILED", "Check the selected provider, market and stay.");
  }

  private static ServerResponse missing() {
    return error(404, "NOT_FOUND", "Provider not found in this market.");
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
