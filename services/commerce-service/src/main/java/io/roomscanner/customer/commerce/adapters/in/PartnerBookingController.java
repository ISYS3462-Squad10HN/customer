package io.roomscanner.customer.commerce.adapters.in;

import io.roomscanner.customer.commerce.application.PartnerBookings;
import io.roomscanner.customer.commerce.application.PartnerBookings.Order;
import io.roomscanner.customer.commerce.application.PartnerBookings.Payment;
import io.roomscanner.customer.commerce.application.PartnerBookings.QuoteRequest;
import io.roomscanner.customer.commerce.application.PartnerBookings.SeparateStay;
import java.util.List;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.*;

/** Stays in another squad's room, booked through the PMS over Kafka. */
@RestController
@Profile({"commerce-demo", "commerce-testing-partner"})
@ConditionalOnProperty(name = "commerce.pms.kafka.enabled", havingValue = "true")
@RequestMapping("/demo/partner")
public class PartnerBookingController {
  private final PartnerBookings bookings;

  public PartnerBookingController(PartnerBookings bookings) {
    this.bookings = bookings;
  }

  public record Cancellation(String reason) {}

  /** The price arrives later: read the order until it is no longer QUOTE_PENDING. */
  @PostMapping
  public Order quote(
      @RequestAttribute("customerId") UUID customer,
      @RequestHeader("Idempotency-Key") String key,
      @RequestBody QuoteRequest request) {
    return bookings.quote(customer, key, request);
  }

  @GetMapping
  public List<Order> list(@RequestAttribute("customerId") UUID customer) {
    return bookings.list(customer);
  }

  @GetMapping("/link")
  public PartnerLink link() {
    return PartnerLink.PMS;
  }

  @GetMapping("/{id}")
  public Order get(@RequestAttribute("customerId") UUID customer, @PathVariable UUID id) {
    return bookings.get(customer, id);
  }

  /** Asks the owner once more after it never answered the first request for a price. */
  @PostMapping("/{id}/quote")
  public Order askAgain(@RequestAttribute("customerId") UUID customer, @PathVariable UUID id) {
    return bookings.askAgain(customer, id);
  }

  @PostMapping("/{id}/payment")
  public Payment openPayment(
      @RequestAttribute("customerId") UUID customer,
      @PathVariable UUID id,
      @RequestBody(required = false) SeparateStay separateStay) {
    return bookings.openPayment(customer, id, separateStay);
  }

  @PostMapping("/{id}/payment-return")
  public Order paymentReturn(@RequestAttribute("customerId") UUID customer, @PathVariable UUID id) {
    return bookings.paymentReturn(customer, id);
  }

  @PostMapping("/{id}/cancellation")
  public Order cancel(
      @RequestAttribute("customerId") UUID customer,
      @PathVariable UUID id,
      @RequestBody(required = false) Cancellation cancellation) {
    return bookings.cancel(customer, id, cancellation == null ? null : cancellation.reason());
  }
}
