package io.roomscanner.customer.commerce.adapters.out;

import io.roomscanner.customer.commerce.CommerceError;
import io.roomscanner.customer.commerce.domain.booking.BookingQuotePolicy.Stay;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/** Discovery's listing of one room. A quote reply carries no names, so both transports need it. */
@Component
@Profile("commerce-demo")
public class RoomListing {
  private static final Duration TIMEOUT = Duration.ofSeconds(2);
  private final HttpClient http = HttpClient.newBuilder().connectTimeout(TIMEOUT).build();
  private final JsonMapper json = new JsonMapper();
  private final String catalogue;

  public RoomListing(
      @Value("${commerce.catalogue:http://discovery-service:8082}") String catalogue) {
    this.catalogue = catalogue;
  }

  private record Listing(UUID providerId, String providerName, List<Room> rooms) {}

  private record Room(
      UUID roomId,
      String roomName,
      BigDecimal pricePerNight,
      String stockBasis,
      Integer availableQuantity) {}

  /** Price and stock are listing data only. They may be missing and are never a quote. */
  public record ListedRoom(
      String providerName,
      String roomName,
      BigDecimal pricePerNight,
      String stockBasis,
      Integer availableQuantity) {}

  public ListedRoom find(Stay stay) {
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
    // HttpRequest's timeout alone need not bound a stalled response body. Bound the full future.
    var received =
        http.sendAsync(
            HttpRequest.newBuilder(uri).timeout(TIMEOUT).GET().build(),
            HttpResponse.BodyHandlers.ofByteArray());
    try {
      var response = received.get(TIMEOUT.toNanos(), TimeUnit.NANOSECONDS);
      if (response.statusCode() == 404)
        throw new CommerceError(404, "NOT_FOUND", "Room not found in this market.");
      if (response.statusCode() != 200) throw unavailable();
      return listed(stay, json.readValue(response.body(), Listing.class));
    } catch (ExecutionException | TimeoutException | JacksonException invalid) {
      received.cancel(true);
      throw unavailable();
    } catch (InterruptedException interrupted) {
      received.cancel(true);
      Thread.currentThread().interrupt();
      throw unavailable();
    }
  }

  private static ListedRoom listed(Stay stay, Listing listing) {
    if (listing == null
        || !stay.providerId().equals(listing.providerId())
        || isBlank(listing.providerName())
        || listing.rooms() == null) throw unavailable();
    var room =
        listing.rooms().stream()
            .filter(r -> r != null && stay.roomId().equals(r.roomId()))
            .findFirst()
            .orElseThrow(RoomListing::unavailable);
    if (isBlank(room.roomName())) throw unavailable();
    return new ListedRoom(
        listing.providerName(),
        room.roomName(),
        room.pricePerNight(),
        room.stockBasis(),
        room.availableQuantity());
  }

  private static boolean isBlank(String text) {
    return text == null || text.isBlank();
  }

  static CommerceError unavailable() {
    return new CommerceError(
        503, "SERVICE_UNAVAILABLE", "The owner could not verify this price. Try again.");
  }
}
