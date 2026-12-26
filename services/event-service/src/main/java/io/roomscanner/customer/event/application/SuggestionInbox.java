package io.roomscanner.customer.event.application;

import io.roomscanner.customer.event.application.ProviderSuggestionExchange.*;
import java.math.BigDecimal;
import java.net.URI;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * Private Event-to-Notification port. Only acknowledge after durable acceptance. Return false for
 * definitive ineligibility and throw for transient or unknown outcomes.
 */
@FunctionalInterface
public interface SuggestionInbox {
  boolean accept(byte[] intent);

  record Event(
      UUID eventId,
      String name,
      String city,
      String country,
      String cityCode,
      LocalDate startDate) {}

  record Stay(
      UUID providerId,
      String accommodationProviderName,
      String name,
      ProviderCategory type,
      URI logoUrl,
      BigDecimal pricePerNight,
      BigDecimal overallRating) {
    static Stay from(Provider p) {
      UUID id = UUID.fromString(p.providerId());
      if (!id.toString().equalsIgnoreCase(p.providerId())
          || p.name().isBlank()
          || p.accommodationProviderName().isBlank())
        throw new IllegalArgumentException("Provider not representable in Inbox");
      return new Stay(
          id,
          p.accommodationProviderName(),
          p.name(),
          p.type(),
          p.logoUrl(),
          p.pricePerNight(),
          p.overallRating());
    }
  }

  record V1(int version, UUID intentId, UUID recipient, Event event, List<Stay> topProviders) {
    public static V1 project(Request request, UUID customer, ReplyPayload reply) {
      RequestPayload p = request.payload();
      var event =
          new Event(
              UUID.fromString(p.eventId()),
              p.eventName(),
              p.eventCity(),
              p.eventCountry(),
              p.eventCityCode(),
              p.eventStartDate());
      var stays = reply.topProviders().stream().map(Stay::from).toList();
      if (stays.stream().map(Stay::providerId).distinct().count() != stays.size())
        throw new IllegalArgumentException("Duplicate provider");
      return new V1(1, request.correlationId(), customer, event, stays);
    }
  }
}
