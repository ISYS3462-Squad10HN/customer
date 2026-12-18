package io.roomscanner.customer.discovery.adapters.in.web;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.roomscanner.customer.discovery.application.SearchProviders;
import io.roomscanner.customer.discovery.application.SearchProviders.Amenity;
import io.roomscanner.customer.discovery.application.SearchProviders.Catalogue;
import io.roomscanner.customer.discovery.application.SearchProviders.Category;
import io.roomscanner.customer.discovery.application.SearchProviders.InvalidSelection;
import io.roomscanner.customer.discovery.application.SearchProviders.InvalidSelection.Reason;
import io.roomscanner.customer.discovery.application.SearchProviders.Match;
import io.roomscanner.customer.discovery.application.SearchProviders.RoomType;
import io.roomscanner.customer.discovery.application.SearchProviders.SourceUnavailable;
import io.roomscanner.customer.discovery.application.SearchProviders.StockBasis;
import java.math.BigDecimal;
import java.time.DateTimeException;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
class ProviderSearchController {
  private final ObjectProvider<Catalogue> catalogue;

  ProviderSearchController(ObjectProvider<Catalogue> catalogue) {
    this.catalogue = catalogue;
  }

  @GetMapping("/providers/search")
  ResponseEntity<?> search(@RequestParam MultiValueMap<String, String> params) {
    try {
      var query = SearchQueryMapper.fromRequest(params);
      Catalogue source = catalogue.getIfAvailable();
      if (source == null) return unavailable();
      var page = new SearchProviders(source).search(query);
      var items = page.matches().stream().map(ProviderSummary::from).toList();
      return ResponseEntity.ok()
          .cacheControl(CacheControl.noStore())
          .body(new SearchPage(items, page.nextCursor(), page.nextCursor() != null));
    } catch (InvalidSelection invalid) {
      boolean cursor = invalid.reason() == Reason.CURSOR;
      var detail =
          cursor
              ? new Detail("cursor", "ERR_INVALID_CURSOR")
              : new Detail("cityCode", "ERR_INVALID_LOCATION");
      return error(
          400,
          "VALIDATION_FAILED",
          cursor ? "Start the search again." : "Choose a valid destination.",
          detail);
    } catch (IllegalArgumentException | DateTimeException invalid) {
      return error(400, "VALIDATION_FAILED", "Check your search criteria and try again.");
    } catch (SourceUnavailable timeout) {
      return unavailable();
    }
  }

  private static ResponseEntity<ApiError> unavailable() {
    return error(503, "SEARCH_UNAVAILABLE", "Could not load rooms right now. Try again.");
  }

  private static ResponseEntity<ApiError> error(
      int status, String code, String message, Detail... details) {
    return ResponseEntity.status(status)
        .cacheControl(CacheControl.noStore())
        .body(new ApiError(code, message, UUID.randomUUID().toString(), List.of(details)));
  }

  record SearchPage(List<ProviderSummary> items, String nextCursor, boolean hasMore) {}

  record Detail(String field, String issue) {}

  record ApiError(
      String code,
      String message,
      String traceId,
      @JsonInclude(JsonInclude.Include.NON_EMPTY) List<Detail> details) {}

  @JsonInclude(JsonInclude.Include.NON_NULL)
  record ProviderSummary(
      String providerId,
      String providerName,
      Category category,
      String city,
      String country,
      String cityCode,
      Set<RoomType> offeredRoomTypes,
      Set<Amenity> amenities,
      StockBasis stockBasis,
      Integer totalAvailableRooms,
      Integer listedRoomCount,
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
          match.stockBasis(),
          match.stockBasis() == StockBasis.STAY_AVAILABILITY ? match.quantity() : null,
          match.stockBasis() == StockBasis.CATALOGUE ? match.quantity() : null,
          match.fromPrice());
    }
  }
}
