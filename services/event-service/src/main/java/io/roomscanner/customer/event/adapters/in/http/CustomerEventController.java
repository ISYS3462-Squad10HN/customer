package io.roomscanner.customer.event.adapters.in.http;

import com.fasterxml.jackson.annotation.JsonUnwrapped;
import io.roomscanner.customer.event.adapters.in.http.EventAdminController.ApiError;
import io.roomscanner.customer.event.adapters.in.http.EventAdminController.EventView;
import io.roomscanner.customer.event.application.EventCatalogue;
import io.roomscanner.customer.event.application.EventFavouriteService;
import io.roomscanner.customer.event.application.EventFavouriteService.Failure;
import io.roomscanner.customer.event.application.EventFavouriteService.Rejected;
import io.roomscanner.customer.event.domain.FavouriteSuggestionSchedule;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.DataAccessException;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.TransactionException;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/events")
@ConditionalOnProperty(name = "roomscanner.event.customer-http.enabled", havingValue = "true")
public final class CustomerEventController {
  private final EventCatalogue catalogue;
  private final EventFavouriteService favourites;

  public CustomerEventController(EventCatalogue catalogue, EventFavouriteService favourites) {
    this.catalogue = catalogue;
    this.favourites = favourites;
  }

  record Locked(UUID eventId, boolean isLocked) {}

  record Full(@JsonUnwrapped EventView event, boolean isLocked, boolean isFavorite) {}

  record Page(List<?> items, String nextCursor) {}

  record Confirmation(UUID favoriteId, UUID eventId, String notificationStatus, Instant notifyAt) {}

  @GetMapping
  Page list(
      HttpServletRequest request,
      @RequestParam(required = false) String city,
      @RequestParam(required = false) String country,
      @RequestParam(required = false) String cityCode,
      @RequestParam(required = false) String cursor,
      @RequestParam(defaultValue = "10") String limit) {
    UUID customer = customer(request);
    int size = Integer.parseInt(limit);
    boolean full = catalogue.canRead(customer, request.isUserInRole("ADMIN"));
    var rows = catalogue.page(customer, city, country, cityCode, cursor, size);
    var items =
        rows.stream()
            .limit(size)
            .map(
                row ->
                    full
                        ? new Full(EventView.from(row.event()), false, row.favourite())
                        : new Locked(row.event().id(), true))
            .toList();
    return new Page(items, rows.size() > size ? rows.get(size - 1).event().id().toString() : null);
  }

  @GetMapping("/{eventId}")
  EventView detail(HttpServletRequest request, @PathVariable String eventId) {
    return EventView.from(
        catalogue.detail(customer(request), request.isUserInRole("ADMIN"), id(eventId)));
  }

  @GetMapping("/favorites")
  Page saved(
      HttpServletRequest request,
      @RequestParam(required = false) String cursor,
      @RequestParam(defaultValue = "10") String limit) {
    var page = favourites.list(customer(request), cursor, Integer.parseInt(limit));
    return new Page(
        page.items().stream()
            .map(item -> new Full(EventView.from(item.event()), false, true))
            .toList(),
        page.nextCursor());
  }

  @PutMapping("/{eventId}/favorite")
  Confirmation save(HttpServletRequest request, @PathVariable String eventId) {
    var saved = favourites.save(customer(request), id(eventId));
    var plan = FavouriteSuggestionSchedule.plan(saved.event(), saved.favouritedAt());
    Instant due = plan.map(FavouriteSuggestionSchedule::dueAt).orElse(null);
    String status =
        due == null ? "EVENT_ENDED" : due.isAfter(saved.favouritedAt()) ? "SCHEDULED" : "REQUESTED";
    return new Confirmation(saved.id(), saved.event().id(), status, due);
  }

  @DeleteMapping("/{eventId}/favorite")
  ResponseEntity<Void> remove(HttpServletRequest request, @PathVariable String eventId) {
    favourites.remove(customer(request), id(eventId));
    return ResponseEntity.noContent().build();
  }

  private static UUID customer(HttpServletRequest request) {
    var principal = request.getUserPrincipal();
    UUID customer = principal == null ? null : parse(principal.getName());
    if (customer == null) throw new Rejected(Failure.UNAUTHENTICATED);
    return customer;
  }

  private static UUID id(String raw) {
    UUID id = parse(raw);
    if (id == null) throw new Rejected(Failure.EVENT_NOT_FOUND);
    return id;
  }

  private static UUID parse(String raw) {
    try {
      if (raw != null && raw.length() == 36) {
        var id = UUID.fromString(raw);
        if (id.toString().equalsIgnoreCase(raw)) return id;
      }
    } catch (IllegalArgumentException invalid) {
      return null;
    }
    return null;
  }

  @ExceptionHandler(Rejected.class)
  ResponseEntity<ApiError> rejected(Rejected e) {
    return switch (e.reason()) {
      case UNAUTHENTICATED -> error(401, "UNAUTHENTICATED", "Sign in to continue.");
      case PREMIUM_REQUIRED ->
          error(403, "PREMIUM_REQUIRED", "Active Premium membership is required.");
      case EVENT_NOT_FOUND -> error(404, "NOT_FOUND", "Event not found.");
    };
  }

  @ExceptionHandler(IllegalArgumentException.class)
  ResponseEntity<ApiError> invalid() {
    return error(400, "VALIDATION_FAILED", "Check the event filters and pagination.");
  }

  @ExceptionHandler({
    EventFavouriteService.EntitlementUnavailable.class,
    DataAccessException.class,
    TransactionException.class
  })
  ResponseEntity<ApiError> unavailable() {
    return error(503, "UNAVAILABLE", "Events are temporarily unavailable.");
  }

  private static ResponseEntity<ApiError> error(int status, String code, String message) {
    return ResponseEntity.status(status)
        .body(new ApiError(code, message, UUID.randomUUID().toString()));
  }
}
