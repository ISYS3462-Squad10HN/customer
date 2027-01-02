package io.roomscanner.customer.discovery.adapters.in.web;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.roomscanner.customer.discovery.application.ProviderMarkets;
import io.roomscanner.customer.discovery.application.SearchProviders;
import io.roomscanner.customer.discovery.application.SearchProviders.Amenity;
import io.roomscanner.customer.discovery.application.SearchProviders.Catalogue;
import io.roomscanner.customer.discovery.application.SearchProviders.Category;
import io.roomscanner.customer.discovery.application.SearchProviders.InvalidSelection;
import io.roomscanner.customer.discovery.application.SearchProviders.Match;
import io.roomscanner.customer.discovery.application.SearchProviders.RoomType;
import io.roomscanner.customer.discovery.application.SearchProviders.SourceUnavailable;
import io.roomscanner.customer.discovery.application.SearchProviders.StockBasis;
import io.roomscanner.customer.discovery.application.SharedCatalogue;
import java.math.BigDecimal;
import java.time.DateTimeException;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.request.async.DeferredResult;

@RestController
class ProviderSearchController {
  private final ObjectProvider<Catalogue> catalogue;
  private final ObjectProvider<SearchProviders.FullText> fullText;

  private final ObjectProvider<SharedCatalogue.Gateway> partner;
  private final AsyncTaskExecutor executor;
  private final boolean kafkaExactEnabled;
  private final boolean pmsRatingProjectionEnabled;
  private final AsyncTaskExecutor kafkaExactExecutor;

  @Bean(name = "discoveryKafkaExactExecutor", defaultCandidate = false)
  static ThreadPoolTaskExecutor discoveryKafkaExactExecutor() {
    var pool = new ThreadPoolTaskExecutor();
    // Do not queue behind the Kafka retry budget or consume shared request workers.
    pool.setCorePoolSize(4);
    pool.setMaxPoolSize(4);
    pool.setQueueCapacity(0);
    pool.setThreadNamePrefix("discovery-kafka-exact-");
    return pool;
  }

  ProviderSearchController(
      ObjectProvider<Catalogue> catalogue,
      ObjectProvider<SharedCatalogue.Gateway> partner,
      ObjectProvider<SearchProviders.FullText> fullText,
      @Qualifier("applicationTaskExecutor") AsyncTaskExecutor executor,
      @Qualifier("discoveryKafkaExactExecutor") AsyncTaskExecutor kafkaExactExecutor,
      @Value("${discovery.catalogue.enabled:false}") boolean kafkaExactEnabled,
      @Value("${discovery.pms.rating-projection-enabled:false}")
          boolean pmsRatingProjectionEnabled) {
    this.kafkaExactEnabled = kafkaExactEnabled;
    this.pmsRatingProjectionEnabled = pmsRatingProjectionEnabled;
    this.partner = partner;
    this.fullText = fullText;
    this.catalogue = catalogue;
    this.executor = executor;
    this.kafkaExactExecutor = kafkaExactExecutor;
  }

  @GetMapping("/providers/search")
  DeferredResult<ResponseEntity<?>> search(@RequestParam MultiValueMap<String, String> params) {
    // Four two-second Kafka attempts plus at most 697 ms of jittered backoff.
    // Keep the existing two-second budget for other sources and disabled rollouts.
    var countries = params.get("country");
    boolean kafkaExact =
        kafkaExactEnabled
            && !params.containsKey("matchMode")
            && (List.of("JP").equals(countries) || List.of("KR").equals(countries));
    var response = new DeferredResult<ResponseEntity<?>>(kafkaExact ? 9000L : 2000L);
    try {
      var work =
          (kafkaExact ? kafkaExactExecutor : executor)
              .submit(
                  () -> {
                    try {
                      response.setResult(searchWithinBudget(params));
                    } catch (Exception failure) {
                      response.setErrorResult(failure);
                    }
                  });
      response.onTimeout(
          () -> {
            // Commit the typed timeout before interrupting a possibly slow source.
            if (response.setResult(unavailable())) work.cancel(true);
          });
      response.onCompletion(() -> work.cancel(true));
    } catch (TaskRejectedException busy) {
      response.setResult(unavailable());
    }
    return response;
  }

  private ResponseEntity<?> searchWithinBudget(MultiValueMap<String, String> params) {
    try {
      var query = SearchQueryMapper.fromRequest(params);
      var modes = params.get("matchMode");
      if (modes != null) {
        if (!modes.equals(List.of(SearchProviders.FULL_TEXT)))
          throw new IllegalArgumentException("Unknown search mode");
        var ranked = SearchProviders.searchFullText(query, fullText.getIfAvailable());
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .body(
                new SearchPage(
                    ranked.matches().stream()
                        .map(m -> ProviderSummary.from(m, null, false))
                        .toList(),
                    ranked.nextCursor(),
                    ranked.nextCursor() != null,
                    SearchProviders.FULL_TEXT));
      }
      Catalogue source;
      if (Set.of("VN", "TH", "DE", "FR").contains(query.country())) {
        if (query.providerName() != null && query.providerName().strip().length() > 100)
          throw new IllegalArgumentException("PMS query exceeds 100 characters");
        if (query.cityCode() != null && SharedCatalogue.owner(query.cityCode()) == null)
          throw new InvalidSelection(InvalidSelection.Reason.LOCATION);
        var gateway = partner.getIfAvailable();
        if (gateway == null) return disconnected();
        source = new SharedCatalogue(gateway);
      } else {
        if (!Set.of("JP", "KR").contains(query.country()))
          throw new InvalidSelection(InvalidSelection.Reason.LOCATION);
        source = catalogue.getIfAvailable();
        if (source != null && kafkaExactEnabled) query = ProviderMarkets.resolveSearch(query);
      }
      if (source == null) return disconnected();
      var page = new SearchProviders(source).search(query);
      var items =
          page.matches().stream()
              .map(
                  m ->
                      ProviderSummary.from(
                          m, SharedCatalogue.owner(m.cityCode()), pmsRatingProjectionEnabled))
              .toList();
      return ResponseEntity.ok()
          .cacheControl(CacheControl.noStore())
          .body(new SearchPage(items, page.nextCursor(), page.nextCursor() != null, null));
    } catch (InvalidSelection invalid) {
      return switch (invalid.reason()) {
        case CURSOR ->
            error(
                400,
                "VALIDATION_FAILED",
                "Start the search again.",
                new Detail("cursor", "ERR_INVALID_CURSOR"));
        case LOCATION ->
            error(
                400,
                "VALIDATION_FAILED",
                "Choose a valid destination.",
                new Detail("cityCode", "ERR_INVALID_LOCATION"));
        case PARTY ->
            error(
                400,
                "VALIDATION_FAILED",
                "Choose at least one guest per room.",
                new Detail("roomQuantity", "ROOMS_EXCEED_GUESTS"));
        case STAY ->
            error(
                400,
                "VALIDATION_FAILED",
                "Choose a stay of 30 nights or fewer.",
                new Detail("checkOutDate", "STAY_TOO_LONG"));
        case REQUEST -> error(400, "VALIDATION_FAILED", "Check your stay details and filters.");
      };
    } catch (IllegalArgumentException | DateTimeException invalid) {
      return error(400, "VALIDATION_FAILED", "Check your search criteria and try again.");
    } catch (SourceUnavailable
        | io.roomscanner.customer.discovery.application.RoomLookup.InvalidReply timeout) {
      return unavailable();
    }
  }

  // An absent adapter is a configuration state. Timeouts and rejected work remain retryable.
  private static ResponseEntity<ApiError> disconnected() {
    return error(
        503,
        "SEARCH_UNAVAILABLE",
        "Listings are not connected yet.",
        new Detail("catalogue", "NOT_CONNECTED"));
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

  record SearchPage(
      List<ProviderSummary> items,
      String nextCursor,
      boolean hasMore,
      @JsonInclude(JsonInclude.Include.NON_NULL) String matchMode) {}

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
      BigDecimal startingPricePerNight,
      String sourceSquadId,
      BigDecimal overallRating,
      Long reviewCount,
      ProviderRatingView rating) {
    static ProviderSummary from(Match match, String owner, boolean exposePmsRating) {
      var rating =
          exposePmsRating && owner != null ? ProviderRatingView.from(match.rating()) : null;
      // The legacy scalars have no coverage qualifier. A partial count is not a total.
      boolean complete = rating != null && rating.missingSources().isEmpty();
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
          match.fromPrice(),
          owner,
          complete ? rating.overallAverage() : null,
          complete ? rating.reviewCount() : null,
          rating);
    }
  }
}
