package io.roomscanner.customer.commerce.adapters.in;

import io.roomscanner.customer.commerce.CommerceError;
import io.roomscanner.customer.commerce.application.BookingCancellationService;
import io.roomscanner.customer.commerce.application.BookingPaymentService;
import java.util.Map;
import java.util.UUID;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@Profile("commerce-demo")
public class PaymentController {
  private final BookingPaymentService payments;
  private final BookingCancellationService cancellations;

  public PaymentController(
      BookingPaymentService payments, BookingCancellationService cancellations) {
    this.payments = payments;
    this.cancellations = cancellations;
  }

  @GetMapping("/payments/{id}")
  public Map<String, Object> payment(
      @RequestAttribute("customerId") UUID customer, @PathVariable UUID id) {
    return payments.read(customer, id);
  }

  @PostMapping("/bookings/{id}/cancellation-requests")
  @ResponseStatus(HttpStatus.ACCEPTED)
  public Map<String, Object> cancel(
      @RequestAttribute("customerId") UUID customer,
      @PathVariable UUID id,
      @RequestHeader("Idempotency-Key") String key,
      @RequestBody Map<String, Object> body) {
    if (!body.isEmpty() && (body.size() != 1 || !(body.get("reason") instanceof String)))
      throw new CommerceError(400, "VALIDATION_FAILED", "Provide only a cancellation reason.");
    cancellations.request(customer, id, key, (String) body.get("reason"));
    return Map.of("bookingId", id, "status", "CANCELLATION_REQUESTED");
  }
}
