package io.roomscanner.customer.event.application;

import io.roomscanner.customer.event.application.EventFavouriteService.EntitlementUnavailable;
import io.roomscanner.customer.event.domain.RegionalEvent;
import java.math.BigDecimal;
import java.net.URI;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

public final class ProviderSuggestionExchange {
  public static final String REPLY_TOPIC = "rs.pp.cp.event-suggestion.reply";

  public enum Status {
    SUCCESS,
    NO_AVAILABLE_PROVIDERS,
    INVALID_LOCATION
  }

  public enum ProviderCategory {
    RESORT,
    HOTEL,
    MOTEL_HOSTEL,
    HOMESTAY
  }

  // The Kafka adapter maps these fields to headers and keys the record by payload.favoriteId().
  public record Request(
      UUID correlationId,
      String idempotencyKey,
      String replyTo,
      Instant sentAt,
      RequestPayload payload) {}

  public record RequestPayload(
      String favoriteId,
      String eventId,
      String eventName,
      String eventCity,
      String eventCountry,
      String eventCityCode,
      LocalDate eventStartDate,
      LocalDate eventEndDate) {
    public boolean matches(ReplyPayload reply) {
      return favoriteId.equals(reply.favoriteId())
          && eventId.equals(reply.eventId())
          && eventCountry.equals(reply.eventCountry())
          && eventCityCode.equals(reply.eventCityCode());
    }
  }

  public record ReplyPayload(
      String favoriteId,
      String eventId,
      String eventCity,
      String eventCountry,
      String eventCityCode,
      Status status,
      Instant publishedAt,
      List<Provider> topProviders) {
    public ReplyPayload {
      requirePartnerId(favoriteId);
      requirePartnerId(eventId);
      Objects.requireNonNull(eventCity, "eventCity");
      if (eventCountry == null
          || !eventCountry.matches("[A-Z]{2}")
          || eventCityCode == null
          || !eventCityCode.matches(eventCountry + "-[A-Z]{3}")) {
        throw new IllegalArgumentException("Invalid event market");
      }
      Objects.requireNonNull(status, "status");
      Objects.requireNonNull(publishedAt, "publishedAt");
      topProviders = List.copyOf(topProviders);
      if (status == Status.SUCCESS && topProviders.isEmpty())
        throw new IllegalArgumentException("Empty success");
      Provider previous = null;
      for (var provider : topProviders) {
        if (provider.overallRating() == null
            || Integer.valueOf(0).equals(provider.availableRooms()))
          throw new IllegalArgumentException("Expected rated available stays");
        if (previous != null) {
          int order = previous.overallRating().compareTo(provider.overallRating());
          int ids = previous.providerId().compareTo(provider.providerId());
          if (order < 0 || ids == 0 || (order == 0 && ids > 0))
            throw new IllegalArgumentException("Invalid Provider ranking");
        }
        previous = provider;
      }
      if (topProviders.size() > 2 || (status != Status.SUCCESS && !topProviders.isEmpty())) {
        throw new IllegalArgumentException("Providers do not match the suggestion status");
      }
    }
  }

  public record Provider(
      String providerId,
      String accommodationProviderName,
      String name,
      ProviderCategory type,
      URI logoUrl,
      BigDecimal pricePerNight,
      BigDecimal overallRating,
      Integer availableRooms) {
    public Provider {
      requirePartnerId(providerId);
      Objects.requireNonNull(accommodationProviderName, "accommodationProviderName");
      Objects.requireNonNull(name, "name");
      Objects.requireNonNull(type, "type");
      if (logoUrl != null && !logoUrl.isAbsolute()) {
        throw new IllegalArgumentException("Provider logo must be an absolute URI");
      }
      if (pricePerNight == null
          || pricePerNight.signum() < 0
          || pricePerNight.stripTrailingZeros().scale() > 2) {
        throw new IllegalArgumentException("Invalid USD nightly price");
      }
      if (overallRating != null
          && (overallRating.compareTo(BigDecimal.ONE) < 0
              || overallRating.compareTo(BigDecimal.valueOf(5)) > 0)) {
        throw new IllegalArgumentException("Provider rating must be between 1 and 5");
      }
      if (availableRooms != null && availableRooms < 0) {
        throw new IllegalArgumentException("Available rooms cannot be negative");
      }
    }
  }

  public interface Jobs {
    // Look up the original request only while its job can accept a reply.
    Optional<RequestPayload> awaitingReply(UUID correlationId);

    // In one transaction recheck the active favourite, schedule, entitlement and pending
    // correlation,
    // finish the job and record any delivery intent. Return false when a reply has lost that race.
    // INVALID_LOCATION finishes the job without a customer delivery intent.
    boolean completeIfCurrent(UUID correlationId, UUID customerId, ReplyPayload reply);
  }

  private final Jobs jobs;
  private final EventFavouriteService favourites;

  public ProviderSuggestionExchange(Jobs jobs, EventFavouriteService favourites) {
    this.jobs = jobs;
    this.favourites = favourites;
  }

  // Build once when dispatching a due job; retain this request for retries of the same job.
  public static Request request(
      UUID correlationId, UUID favouriteId, RegionalEvent event, Instant sentAt) {
    Objects.requireNonNull(correlationId, "correlationId");
    Objects.requireNonNull(sentAt, "sentAt");
    RegionalEvent.Details details = event.details();
    RegionalEvent.Market market = details.market();
    RequestPayload payload =
        new RequestPayload(
            favouriteId.toString(),
            event.id().toString(),
            details.name(),
            market.city(),
            market.country(),
            market.cityCode(),
            details.startDate(),
            details.endDate());
    return new Request(
        correlationId, "event-suggestion-" + correlationId, REPLY_TOPIC, sentAt, payload);
  }

  /**
   * Returns false for a stale, mismatched or ineligible reply.
   *
   * @throws EntitlementUnavailable when Premium cannot be verified. Leave the job awaiting its
   *     reply and retry the same record with the original correlation instead of acknowledging it.
   */
  public boolean accept(UUID correlationId, ReplyPayload reply) throws EntitlementUnavailable {
    Objects.requireNonNull(correlationId, "correlationId");
    Objects.requireNonNull(reply, "reply");
    return jobs.awaitingReply(correlationId)
        .filter(request -> request.matches(reply))
        .flatMap(request -> favourites.eligibleSuggestionRecipient(correlationId))
        .map(customerId -> jobs.completeIfCurrent(correlationId, customerId, reply))
        .orElse(false);
  }

  private static void requirePartnerId(String value) {
    if (value == null || value.isEmpty() || value.codePointCount(0, value.length()) > 64) {
      throw new IllegalArgumentException("Expected an opaque CP or PP identifier");
    }
  }
}
