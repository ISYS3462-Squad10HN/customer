package io.roomscanner.customer.discovery.adapters.in.web;

import io.roomscanner.customer.discovery.application.BrowsePartners;
import io.roomscanner.customer.discovery.application.PmsCatalogue;
import io.roomscanner.customer.discovery.application.PmsCatalogue.Mode;
import io.roomscanner.customer.discovery.application.SearchProviders;
import io.roomscanner.customer.discovery.application.SearchProviders.Amenity;
import io.roomscanner.customer.discovery.application.SearchProviders.Catalogue;
import io.roomscanner.customer.discovery.application.SearchProviders.Category;
import io.roomscanner.customer.discovery.application.SearchProviders.Match;
import io.roomscanner.customer.discovery.application.SearchProviders.RoomType;
import io.roomscanner.customer.discovery.application.SearchProviders.SourceUnavailable;
import java.math.BigDecimal;
import java.time.DateTimeException;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
class ProviderSearchController {
  private final ObjectProvider<Catalogue> catalogue;

  private final ObjectProvider<PmsCatalogue> partner;

  ProviderSearchController(
      ObjectProvider<Catalogue> catalogue, ObjectProvider<PmsCatalogue> partner) {
    this.partner = partner;
    this.catalogue = catalogue;
  }

  @GetMapping("/providers/search")
  ResponseEntity<?> search(@RequestParam MultiValueMap<String, String> params) {
    try {
      var query = SearchQueryMapper.fromRequest(params);
      String raw = SearchQueryMapper.one(params, "matchMode");
      Mode mode = raw == null ? Mode.ALL : Mode.valueOf(raw);
      if (params.containsKey("branchId")) throw new IllegalArgumentException();
      if (query.country().equals("VN") || query.country().equals("TH")) {
        var result = new BrowsePartners(partner.getIfAvailable()).search(query, mode);
        var items =
            result.page().items().stream()
                .map(provider -> PartnerViews.summary(provider, result.market()))
                .toList();
        var next = result.page().nextCursor();
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .body(new SearchPage<>(items, next, next != null));
      }
      if (mode != Mode.ALL || !Set.of("JP", "KR").contains(query.country())) {
        throw new IllegalArgumentException();
      }
      Catalogue source = catalogue.getIfAvailable();
      if (source == null) return unavailable();
      var page = new SearchProviders(source).search(query);
      var items = page.matches().stream().map(ProviderSummary::from).toList();
      return ResponseEntity.ok()
          .cacheControl(CacheControl.noStore())
          .body(new SearchPage<>(items, page.nextCursor(), page.nextCursor() != null));
    } catch (IllegalArgumentException | DateTimeException invalid) {
      return error(400, "VALIDATION_FAILED", "Check your search criteria and try again.");
    } catch (SourceUnavailable timeout) {
      return unavailable();
    }
  }

  @GetMapping({"/providers/{providerId}/rooms", "/providers/{providerId}/rooms/{roomId}"})
  ResponseEntity<?> rooms(
      @PathVariable String providerId,
      @PathVariable(required = false) String roomId,
      @RequestParam MultiValueMap<String, String> params) {
    String code = SearchQueryMapper.one(params, "cityCode");
    if (code == null || !code.matches("(VN|TH)-[A-Z]{3}")) throw new IllegalArgumentException();
    var allowed =
        roomId == null
            ? Set.of(
                "cityCode",
                "checkInDate",
                "checkOutDate",
                "roomQuantity",
                "branchId",
                "cursor",
                "limit")
            : Set.of("cityCode", "checkInDate", "checkOutDate");
    if (!allowed.containsAll(params.keySet())) throw new IllegalArgumentException();
    SearchQueryMapper.readStay(params);
    UUID id = uuid(providerId);
    if (roomId != null) {
      var key = uuid(roomId);
      var room = new BrowsePartners(partner.getIfAvailable()).detail(id, code, key);
      return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(PartnerViews.room(room));
    }
    String branch = SearchQueryMapper.one(params, "branchId");
    Integer limit = SearchQueryMapper.integer(params, "limit", 1, 50);
    var request =
        new PmsCatalogue.Rooms(
            id,
            code,
            branch == null ? null : uuid(branch),
            limit == null ? 10 : limit,
            SearchQueryMapper.cursor(params));
    var result = new BrowsePartners(partner.getIfAvailable()).list(request);
    return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(PartnerViews.list(result));
  }

  private static UUID uuid(String value) {
    var id = UUID.fromString(value);
    if (!id.toString().equalsIgnoreCase(value)) throw new IllegalArgumentException();
    return id;
  }

  @ExceptionHandler({IllegalArgumentException.class, DateTimeException.class})
  ResponseEntity<ApiError> invalid() {
    return error(400, "VALIDATION_FAILED", "Check the selected market and search criteria.");
  }

  @ExceptionHandler(PmsCatalogue.InvalidCursor.class)
  ResponseEntity<ApiError> expired() {
    return error(400, "INVALID_CURSOR", "Start again to see current results.");
  }

  @ExceptionHandler(PmsCatalogue.Unavailable.class)
  ResponseEntity<ApiError> partnerUnavailable() {
    return unavailable();
  }

  @ExceptionHandler(PmsCatalogue.Missing.class)
  ResponseEntity<ApiError> missing() {
    return error(404, "NOT_FOUND", "Listing not found in this market.");
  }

  private static ResponseEntity<ApiError> unavailable() {
    return error(503, "SEARCH_UNAVAILABLE", "Could not load rooms right now. Try again.");
  }

  private static ResponseEntity<ApiError> error(int status, String code, String message) {
    return ResponseEntity.status(status)
        .cacheControl(CacheControl.noStore())
        .body(new ApiError(code, message, UUID.randomUUID().toString()));
  }

  record SearchPage<T>(List<T> items, String nextCursor, boolean hasMore) {}

  record ApiError(String code, String message, String traceId) {}

  record ProviderSummary(
      String providerId,
      String providerName,
      Category category,
      String city,
      String country,
      String cityCode,
      Set<RoomType> offeredRoomTypes,
      Set<Amenity> amenities,
      String stockBasis,
      int totalAvailableRooms,
      BigDecimal startingPricePerNight) {
    static ProviderSummary from(Match match) {
      return new ProviderSummary(
          match.id(),
          match.name(),
          match.category(),
          match.city(),
          match.country(),
          match.cityCode(),
          match.roomTypes(),
          match.amenities(),
          "STAY_AVAILABILITY",
          match.availableRooms(),
          match.fromPrice());
    }
  }
}
