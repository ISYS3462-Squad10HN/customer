package io.roomscanner.customer.commerce.adapters.out;

import io.roomscanner.customer.commerce.CommerceError;
import io.roomscanner.customer.commerce.application.OwnerQuotes;
import io.roomscanner.customer.commerce.domain.booking.BookingQuotePolicy.OwnerPrice;
import io.roomscanner.customer.commerce.domain.booking.BookingQuotePolicy.Stay;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.temporal.ChronoUnit;
import java.util.Currency;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/** Synthetic owner for local rehearsals only. Live prices require Team 20's quote exchange. */
@Component
@Profile("commerce-demo")
public class ProviderQuoteAdapter implements OwnerQuotes {
  private static final Duration TIMEOUT = Duration.ofSeconds(2);
  private final HttpClient http = HttpClient.newBuilder().connectTimeout(TIMEOUT).build();
  private final JsonMapper json = new JsonMapper();
  private final String catalogue;

  public ProviderQuoteAdapter(
      @Value("${commerce.catalogue:http://discovery-service:8082}") String catalogue) {
    this.catalogue = catalogue;
  }

  private record Listing(UUID providerId, String providerName, java.util.List<Room> rooms) {}

  private record Room(
      UUID roomId,
      String roomName,
      BigDecimal pricePerNight,
      String stockBasis,
      Integer availableQuantity) {}

  public Offer quote(Stay stay, boolean premium, boolean repriced) {
    var uri =
        URI.create(
            catalogue
                + "/providers/"
                + stay.providerId()
                + "/rooms"
                + "?cityCode="
                + stay.cityCode()
                + "&checkInDate="
                + stay.checkInDate()
                + "&checkOutDate="
                + stay.checkOutDate());
    try {
      var response =
          http.send(
              HttpRequest.newBuilder(uri).timeout(TIMEOUT).GET().build(),
              HttpResponse.BodyHandlers.ofByteArray());
      if (response.statusCode() == 404)
        throw new CommerceError(404, "NOT_FOUND", "Room not found in this market.");
      if (response.statusCode() != 200) throw unavailable();
      var listing = json.readValue(response.body(), Listing.class);
      if (listing == null
          || !stay.providerId().equals(listing.providerId())
          || listing.providerName() == null
          || listing.providerName().isBlank()
          || listing.rooms() == null) throw unavailable();
      var room =
          listing.rooms().stream()
              .filter(r -> r != null && stay.roomId().equals(r.roomId()))
              .findFirst()
              .orElseThrow(ProviderQuoteAdapter::unavailable);
      if (!"STAY_AVAILABILITY".equals(room.stockBasis())
          || room.availableQuantity() == null
          || room.roomName() == null
          || room.roomName().isBlank()
          || room.pricePerNight() == null
          || room.pricePerNight().signum() <= 0) throw unavailable();
      if (room.availableQuantity() < stay.roomQuantity()) {
        throw new CommerceError(
            422, "ROOM_UNAVAILABLE", "There are not enough rooms for this stay.");
      }
      // Fixture rates only. Discovery lists USD per night. KRW uses zero decimal places.
      boolean korea = stay.cityCode().startsWith("KR-");
      long nights = ChronoUnit.DAYS.between(stay.checkInDate(), stay.checkOutDate());
      var total =
          room.pricePerNight()
              .multiply(BigDecimal.valueOf(korea ? 1400 : 100))
              .multiply(BigDecimal.valueOf(nights))
              .multiply(BigDecimal.valueOf(stay.roomQuantity()));
      if (repriced) total = total.add(BigDecimal.valueOf(korea ? 20000 : 1500));
      long gross = total.longValueExact();
      if (gross > 9007199254740991L) throw unavailable();
      long discount =
          premium ? total.movePointLeft(1).setScale(0, RoundingMode.HALF_UP).longValueExact() : 0;
      return new Offer(
          listing.providerName(),
          room.roomName(),
          new OwnerPrice(Currency.getInstance(korea ? "KRW" : "USD"), gross - discount, discount));
    } catch (IOException | JacksonException | ArithmeticException invalid) {
      throw unavailable();
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      throw unavailable();
    }
  }

  private static CommerceError unavailable() {
    return new CommerceError(
        503, "SERVICE_UNAVAILABLE", "The owner could not verify this price. Try again.");
  }
}
