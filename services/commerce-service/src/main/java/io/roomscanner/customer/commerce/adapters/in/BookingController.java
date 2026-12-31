package io.roomscanner.customer.commerce.adapters.in;

import io.roomscanner.customer.commerce.CommerceError;
import io.roomscanner.customer.commerce.application.BookingCheckoutService;
import io.roomscanner.customer.commerce.application.BookingCheckoutService.*;
import io.roomscanner.customer.commerce.application.CommerceStore.Booking;
import io.roomscanner.customer.commerce.domain.booking.BookingQuotePolicy.Stay;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@Profile("commerce")
public class BookingController {
  private static final String SIMULATED_CARD = "[A-Za-z][A-Za-z0-9_-]{1,199}";
  private final BookingCheckoutService bookings;
  private final boolean demo;
  private static final Set<String> STAY_FIELDS =
      Set.of(
          "providerId",
          "roomId",
          "cityCode",
          "checkInDate",
          "checkOutDate",
          "roomQuantity",
          "adults",
          "children",
          "appliedDiscountId");

  public BookingController(BookingCheckoutService bookings, Environment environment) {
    this.bookings = bookings;
    this.demo = environment.matchesProfiles("commerce-demo");
  }

  @PostMapping("/booking-quotes")
  public Price quote(
      @RequestAttribute("customerId") UUID customer,
      @RequestHeader("Idempotency-Key") String key,
      @RequestBody Map<String, Object> body,
      @RequestHeader(value = "X-Demo-Reprice", defaultValue = "false") boolean reprice) {
    Stay stay = stay(body, Set.of("refreshOf"));
    return bookings.quote(
        customer,
        key,
        new QuoteRequest(
            stay,
            discount(body),
            body.containsKey("refreshOf") ? id(body, "refreshOf") : null,
            demo && reprice));
  }

  @PostMapping("/bookings")
  @ResponseStatus(HttpStatus.ACCEPTED)
  public Result checkout(
      @RequestAttribute("customerId") UUID customer,
      @RequestHeader("Idempotency-Key") String key,
      @RequestBody Map<String, Object> body) {
    Stay stay = stay(body, Set.of("acceptedQuoteId", "paymentMethodToken"));
    String token = text(body, "paymentMethodToken");
    // Only the demo may name a simulated card. Anywhere else the card form must supply it.
    if (!token.matches(CardPaymentController.CARD_TOKEN)
        && !(demo && token.matches(SIMULATED_CARD))) throw invalid();
    return bookings.checkout(
        customer,
        key,
        new CheckoutRequest(stay, discount(body), id(body, "acceptedQuoteId"), token));
  }

  public record Recovery(UUID bookingId, String paymentStatus) {}

  @GetMapping("/bookings/recovery")
  public Recovery recovery(
      @RequestAttribute("customerId") UUID customer, @RequestParam UUID quoteId) {
    var booking = bookings.recoverBooking(customer, quoteId);
    return new Recovery(booking.bookingId(), booking.paymentStatus());
  }

  @GetMapping("/bookings/{bookingId}")
  public Booking detail(
      @RequestAttribute("customerId") UUID customer, @PathVariable UUID bookingId) {
    return bookings.detail(customer, bookingId);
  }

  @GetMapping("/bookings")
  public Page list(
      @RequestAttribute("customerId") UUID customer,
      @RequestParam String group,
      @RequestParam(required = false) String cursor,
      @RequestParam(defaultValue = "10") int limit) {
    return bookings.list(customer, group, cursor, limit);
  }

  private static Stay stay(Map<String, Object> body, Set<String> extra) {
    for (String key : body.keySet())
      if (!STAY_FIELDS.contains(key) && !extra.contains(key)) throw invalid();
    try {
      return new Stay(
          id(body, "providerId"),
          id(body, "roomId"),
          text(body, "cityCode"),
          LocalDate.parse(text(body, "checkInDate")),
          LocalDate.parse(text(body, "checkOutDate")),
          number(body, "roomQuantity"),
          number(body, "adults"),
          number(body, "children"));
    } catch (IllegalArgumentException | DateTimeException invalidDateOrStay) {
      throw invalid();
    }
  }

  private static UUID id(Map<String, Object> body, String field) {
    String value = text(body, field);
    try {
      UUID parsed = UUID.fromString(value);
      if (!parsed.toString().equalsIgnoreCase(value)) throw invalid();
      return parsed;
    } catch (IllegalArgumentException invalidId) {
      throw invalid();
    }
  }

  private static String discount(Map<String, Object> body) {
    return body.get("appliedDiscountId") == null ? null : text(body, "appliedDiscountId");
  }

  private static String text(Map<String, Object> body, String key) {
    if (body.get(key) instanceof String value && !value.isBlank()) return value;
    throw invalid();
  }

  private static int number(Map<String, Object> body, String key) {
    if (body.get(key) instanceof Integer value) return value;
    throw invalid();
  }

  private static CommerceError invalid() {
    return new CommerceError(
        400, "VALIDATION_FAILED", "Check your room, travel dates and guest counts.");
  }
}
