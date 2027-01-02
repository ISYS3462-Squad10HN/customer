package io.roomscanner.customer.discovery.adapters.in.web;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.roomscanner.customer.discovery.application.RoomLookup;
import io.roomscanner.customer.discovery.application.RoomLookup.Basis;
import io.roomscanner.customer.discovery.application.RoomLookup.Catalogue;
import io.roomscanner.customer.discovery.application.RoomLookup.Room;
import io.roomscanner.customer.discovery.application.RoomLookup.Selection;
import io.roomscanner.customer.discovery.application.SearchProviders.Amenity;
import io.roomscanner.customer.discovery.application.SearchProviders.Category;
import io.roomscanner.customer.discovery.application.SearchProviders.RoomType;
import io.roomscanner.customer.discovery.application.SharedCatalogue;
import io.roomscanner.customer.discovery.application.StayRules;
import java.math.BigDecimal;
import java.net.URI;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeoutException;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
class ProviderRoomsController {
  private static final Set<String> FIELDS =
      Set.of("cityCode", "checkInDate", "checkOutDate", "roomQuantity", "adults", "children");
  private final ObjectProvider<Catalogue> source;
  private final boolean testingMarkets;
  private final boolean pmsRatingProjectionEnabled;

  private final ObjectProvider<SharedCatalogue.Gateway> partner;

  ProviderRoomsController(
      ObjectProvider<Catalogue> source,
      ObjectProvider<SharedCatalogue.Gateway> partner,
      @Value("${discovery.catalogue.testing-markets:false}") boolean testingMarkets,
      @Value("${discovery.pms.rating-projection-enabled:false}")
          boolean pmsRatingProjectionEnabled) {
    this.testingMarkets = testingMarkets;
    this.pmsRatingProjectionEnabled = pmsRatingProjectionEnabled;
    this.partner = partner;
    this.source = source;
  }

  @GetMapping({"/providers/{providerId}/rooms", "/providers/{providerId}/rooms/{roomId}"})
  ResponseEntity<?> lookup(
      @PathVariable String providerId,
      @PathVariable(required = false) String roomId,
      @RequestParam MultiValueMap<String, String> params) {
    Selection query;
    UUID id;
    final UUID branch;
    try {
      if (params.keySet().stream()
              .anyMatch(key -> !FIELDS.contains(key) && !(roomId != null && key.equals("branchId")))
          || params.values().stream().anyMatch(values -> values.size() != 1)) return invalid();
      var city = params.getFirst("cityCode");
      if (city == null
          || (!io.roomscanner.customer.discovery.application.ProviderMarkets.allows(
                  city, testingMarkets)
              && SharedCatalogue.owner(city) == null)) return invalid();
      var arrival = date(params.getFirst("checkInDate"));
      var departure = date(params.getFirst("checkOutDate"));
      if ((arrival == null) != (departure == null)
          || (arrival != null && !departure.isAfter(arrival))) return invalid();
      if (StayRules.exceedsLocalLimit(city.substring(0, 2), arrival, departure))
        return error(
            400,
            "VALIDATION_FAILED",
            "Choose a stay of 30 nights or fewer.",
            new ErrorDetail("checkOutDate", "STAY_TOO_LONG"));
      var raw = params.getFirst("roomQuantity");
      int count = raw == null ? 1 : Integer.parseInt(raw);
      if (count < 1 || (roomId != null && count > 20)) return invalid();
      Integer adults = guestCount(params.getFirst("adults"), 1);
      Integer children = guestCount(params.getFirst("children"), 0);
      if (adults == null && children != null) return invalid();
      if (SharedCatalogue.owner(city) != null
          && (adults != null || (roomId != null && raw != null))) return invalid();
      if (adults != null && count > adults + (children == null ? 0 : children))
        return error(
            400,
            "VALIDATION_FAILED",
            "Choose at least one guest per room.",
            new ErrorDetail("roomQuantity", "ROOMS_EXCEED_GUESTS"));
      id = roomId == null ? null : uuid(roomId);
      var selected = params.getFirst("branchId");
      branch = selected == null ? null : uuid(selected);
      boolean detailQuantity = id != null && raw != null;
      query =
          new Selection(
              city,
              uuid(providerId),
              arrival,
              departure,
              count,
              detailQuantity,
              adults,
              children,
              detailQuantity || adults != null ? branch : null);
    } catch (IllegalArgumentException | DateTimeException ex) {
      return invalid();
    }
    Catalogue catalogue;
    boolean shared = SharedCatalogue.owner(query.cityCode()) != null;
    if (shared) {
      var gateway = partner.getIfAvailable();
      if (gateway == null) return unavailable();
      catalogue = new SharedCatalogue(gateway);
    } else catalogue = source.getIfAvailable();
    if (catalogue == null) return unavailable();
    var lookup = new RoomLookup(catalogue);
    try {
      if (id != null)
        return lookup
            .detail(query, id)
            // The owner is not told the branch. A reply without one is no proof of a match.
            .filter(found -> branch == null || branch.equals(found.branchId()))
            .map(room -> ok(RoomView.from(room)))
            .orElseGet(ProviderRoomsController::missing);
      return lookup
          .list(query)
          .map(
              list ->
                  ok(
                      new Rooms(
                          list.providerId(),
                          list.providerName(),
                          list.category(),
                          list.rooms().stream().map(RoomView::from).toList(),
                          shared && pmsRatingProjectionEnabled
                              ? ProviderRatingView.from(list.rating())
                              : null)))
          .orElseGet(ProviderRoomsController::missing);
    } catch (RoomLookup.UnavailableStay ex) {
      return error(422, "ROOM_UNAVAILABLE", "This room cannot accommodate the selected stay.");
    } catch (
        io.roomscanner.customer.discovery.application.SearchProviders.InvalidSelection unknown) {
      return invalid();
    } catch (TimeoutException | RoomLookup.InvalidReply ex) {
      return unavailable();
    }
  }

  private static Integer guestCount(String raw, int minimum) {
    if (raw == null) return null;
    if (!raw.matches("[0-9]+")) throw new IllegalArgumentException();
    int count = Integer.parseInt(raw);
    if (count < minimum || count > 30) throw new IllegalArgumentException();
    return count;
  }

  private static UUID uuid(String raw) {
    UUID id = UUID.fromString(raw);
    if (!id.toString().equalsIgnoreCase(raw)) throw new IllegalArgumentException();
    return id;
  }

  private static LocalDate date(String raw) {
    return raw == null ? null : LocalDate.parse(raw);
  }

  private static ResponseEntity<Object> ok(Object value) {
    return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(value);
  }

  private static ResponseEntity<Object> invalid() {
    return error(400, "VALIDATION_FAILED", "Check the provider, market and stay.");
  }

  private static ResponseEntity<Object> missing() {
    return error(404, "NOT_FOUND", "Provider or room not found in this market.");
  }

  private static ResponseEntity<Object> unavailable() {
    return error(503, "SERVICE_UNAVAILABLE", "The room catalogue is temporarily unavailable.");
  }

  private static ResponseEntity<Object> error(
      int status, String code, String message, ErrorDetail... details) {
    return ResponseEntity.status(status)
        .cacheControl(CacheControl.noStore())
        .body(new ErrorBody(code, message, UUID.randomUUID().toString(), List.of(details)));
  }

  record ErrorDetail(String field, String issue) {}

  record ErrorBody(
      String code,
      String message,
      String traceId,
      @JsonInclude(JsonInclude.Include.NON_EMPTY) List<ErrorDetail> details) {}

  record Rooms(
      UUID providerId,
      String providerName,
      Category category,
      List<RoomView> rooms,
      @JsonInclude(JsonInclude.Include.NON_NULL) ProviderRatingView rating) {}

  record Policy(
      String policyId,
      String packageName,
      BigDecimal discountPercentage,
      String eligibleMembership) {}

  record RoomView(
      UUID roomId,
      @JsonInclude(JsonInclude.Include.NON_NULL) UUID branchId,
      @JsonInclude(JsonInclude.Include.NON_NULL) String branchAddress,
      String roomName,
      RoomType roomType,
      Basis stockBasis,
      @JsonInclude(JsonInclude.Include.NON_NULL) Integer availableQuantity,
      @JsonInclude(JsonInclude.Include.NON_NULL) Integer listedQuantity,
      BigDecimal pricePerNight,
      Set<Amenity> amenities,
      List<URI> images,
      Policy discountPolicy) {
    static RoomView from(Room room) {
      boolean dated = room.basis() == Basis.STAY_AVAILABILITY;
      var policy = room.discount();
      return new RoomView(
          room.roomId(),
          room.branchId(),
          room.branchAddress(),
          room.roomName(),
          room.roomType(),
          room.basis(),
          dated ? room.quantity() : null,
          dated ? null : room.quantity(),
          room.pricePerNight(),
          room.amenities(),
          room.images(),
          policy == null
              ? null
              : new Policy(
                  policy.policyId(), policy.packageName(), policy.discountPercentage(), "PREMIUM"));
    }
  }
}
