package io.roomscanner.customer.event.adapters.in.http;

import io.roomscanner.customer.event.application.EventAdministration;
import io.roomscanner.customer.event.application.EventAdministration.Actor;
import io.roomscanner.customer.event.application.EventAdministration.Create;
import io.roomscanner.customer.event.application.EventAdministration.Edit;
import io.roomscanner.customer.event.application.EventAdministration.Rejected;
import io.roomscanner.customer.event.domain.RegionalEvent;
import jakarta.servlet.http.HttpServletRequest;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.Set;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.transaction.TransactionException;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

@RestController
@RequestMapping("/events")
@ConditionalOnProperty(name = "roomscanner.event.admin-http.enabled", havingValue = "true")
public final class EventAdminController {
  private static final Set<String> FIELDS =
      Set.of(
          "name", "description", "city", "country", "cityCode", "timeZone", "startDate", "endDate");
  private final EventAdministration administration;

  public EventAdminController(EventAdministration administration) {
    this.administration = administration;
  }

  @PostMapping(consumes = "application/json")
  public ResponseEntity<EventView> create(HttpServletRequest request, @RequestBody JsonNode body) {
    Actor actor = requireAdmin(request);
    Input in = read(body, false);
    var event =
        administration.create(
            actor,
            new Create(
                in.name(),
                in.description(),
                in.city(),
                in.country(),
                in.cityCode(),
                in.timeZone(),
                in.startDate(),
                in.endDate()));
    return ResponseEntity.status(HttpStatus.CREATED).body(EventView.from(event));
  }

  @PatchMapping(path = "/{eventId}", consumes = "application/merge-patch+json")
  public EventView edit(
      HttpServletRequest request, @PathVariable String eventId, @RequestBody JsonNode body) {
    Actor actor = requireAdmin(request);
    UUID id = eventId(eventId);
    Input in = read(body, true);
    return EventView.from(
        administration.update(
            actor,
            id,
            new Edit(
                in.name(),
                in.description(),
                in.city(),
                in.country(),
                in.cityCode(),
                in.timeZone(),
                in.startDate(),
                in.endDate())));
  }

  @DeleteMapping("/{eventId}")
  public ResponseEntity<Void> delete(HttpServletRequest request, @PathVariable String eventId) {
    Actor actor = requireAdmin(request);
    administration.remove(actor, eventId(eventId));
    return ResponseEntity.noContent().build();
  }

  // Only the authenticated servlet context supplies identity. Do not accept a caller's role header.
  private static Actor requireAdmin(HttpServletRequest request) {
    if (request.getUserPrincipal() == null) {
      throw new Rejected(EventAdministration.Failure.UNAUTHENTICATED);
    }
    if (!request.isUserInRole("ADMIN")) {
      throw new Rejected(EventAdministration.Failure.FORBIDDEN);
    }
    return Actor.ADMIN;
  }

  private static UUID eventId(String value) {
    try {
      UUID id = UUID.fromString(value);
      if (id.toString().equalsIgnoreCase(value)) {
        return id;
      }
    } catch (IllegalArgumentException ignored) {
      // A malformed ID cannot identify an event.
    }
    throw new Rejected(EventAdministration.Failure.NOT_FOUND);
  }

  private static Input read(JsonNode object, boolean patch) {
    if (!object.isObject() || (patch && object.isEmpty())) {
      throw new IllegalArgumentException("Expected an event object");
    }
    if (patch && !FIELDS.containsAll(object.propertyNames())) {
      throw new IllegalArgumentException("Unknown patch field");
    }
    String country = field(object, "country", !patch);
    String code = field(object, "cityCode", false);
    if ((country != null && !country.matches("[A-Z]{2}"))
        || (code != null && !code.matches("[A-Z]{2}-[A-Z]{3}"))
        || (country != null && code != null && !code.startsWith(country + "-"))) {
      throw new IllegalArgumentException("Invalid market");
    }
    return new Input(
        field(object, "name", !patch),
        field(object, "description", !patch),
        field(object, "city", !patch),
        country,
        code,
        field(object, "timeZone", !patch),
        date(field(object, "startDate", !patch)),
        date(field(object, "endDate", !patch)));
  }

  private static String field(JsonNode object, String key, boolean required) {
    JsonNode value = object.get(key);
    if (value == null && !required) {
      return null;
    }
    if (value == null || !value.isTextual()) {
      throw new IllegalArgumentException("Invalid field: " + key);
    }
    return value.stringValue();
  }

  private static LocalDate date(String value) {
    if (value == null) {
      return null;
    }
    if (!value.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}")) {
      throw new IllegalArgumentException("Expected an ISO calendar date");
    }
    try {
      return LocalDate.parse(value);
    } catch (DateTimeParseException ex) {
      throw new IllegalArgumentException("Invalid calendar date", ex);
    }
  }

  @ExceptionHandler({IllegalArgumentException.class, HttpMessageNotReadableException.class})
  ResponseEntity<ApiError> invalid() {
    return error(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", "Some event fields are invalid.");
  }

  @ExceptionHandler(Rejected.class)
  ResponseEntity<ApiError> rejected(Rejected ex) {
    return switch (ex.reason()) {
      case UNAUTHENTICATED ->
          error(HttpStatus.UNAUTHORIZED, "UNAUTHENTICATED", "Sign in to continue.");
      case FORBIDDEN -> error(HttpStatus.FORBIDDEN, "FORBIDDEN", "An administrator is required.");
      case NOT_FOUND -> error(HttpStatus.NOT_FOUND, "NOT_FOUND", "Event not found.");
      // The pinned operations do not publish a 409. Preserve retryability without changing the wire
      // contract.
      case CONCURRENT_EDIT ->
          error(
              HttpStatus.SERVICE_UNAVAILABLE,
              "UNAVAILABLE",
              "The event changed. Refresh and retry if the edit is still needed.");
    };
  }

  @ExceptionHandler({DataAccessException.class, TransactionException.class})
  ResponseEntity<ApiError> unavailable() {
    return error(
        HttpStatus.SERVICE_UNAVAILABLE, "UNAVAILABLE", "Event storage is temporarily unavailable.");
  }

  private static ResponseEntity<ApiError> error(HttpStatus code, String name, String message) {
    return ResponseEntity.status(code)
        .body(new ApiError(name, message, UUID.randomUUID().toString()));
  }

  private record Input(
      String name,
      String description,
      String city,
      String country,
      String cityCode,
      String timeZone,
      LocalDate startDate,
      LocalDate endDate) {}

  public record ApiError(String code, String message, String traceId) {}

  public record EventView(
      UUID eventId,
      String name,
      String description,
      String city,
      String country,
      String cityCode,
      String timeZone,
      LocalDate startDate,
      LocalDate endDate) {
    private static EventView from(RegionalEvent event) {
      var details = event.details();
      var market = details.market();
      return new EventView(
          event.id(),
          details.name(),
          details.description(),
          market.city(),
          market.country(),
          market.cityCode(),
          market.timeZone().getId(),
          details.startDate(),
          details.endDate());
    }
  }
}
