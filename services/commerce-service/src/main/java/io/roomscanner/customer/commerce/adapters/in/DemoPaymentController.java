package io.roomscanner.customer.commerce.adapters.in;

import com.stripe.net.Webhook;
import io.roomscanner.customer.commerce.CommerceError;
import io.roomscanner.customer.commerce.application.BookingCheckoutService;
import io.roomscanner.customer.commerce.application.BookingPaymentService;
import io.roomscanner.customer.commerce.application.CheckoutAdmission;
import io.roomscanner.customer.commerce.application.DemoPaymentProcessor;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.json.JsonMapper;

/** Rehearsal helpers that settle a payment without a card form. Never part of real Commerce. */
@RestController
@Profile("commerce-demo")
public class DemoPaymentController {
  private final String secret;
  private final StripeWebhookController webhook;
  private final BookingCheckoutService bookings;
  private final BookingPaymentService payments;
  private final DemoPaymentProcessor processor;
  private final JdbcTemplate db;
  private final Clock clock;

  @Value("${commerce.checkout.enabled:true}")
  private boolean checkoutEnabled = true;

  private final JsonMapper json = JsonMapper.builder().build();

  public DemoPaymentController(
      @Value("${commerce.webhook.secret}") String secret,
      StripeWebhookController webhook,
      BookingCheckoutService bookings,
      BookingPaymentService payments,
      DemoPaymentProcessor processor,
      JdbcTemplate db,
      Clock clock) {
    this.secret = secret;
    this.webhook = webhook;
    this.bookings = bookings;
    this.payments = payments;
    this.processor = processor;
    this.db = db;
    this.clock = clock;
  }

  @GetMapping("/demo/recover")
  public BookingCheckoutService.Result recover(
      @RequestAttribute("customerId") UUID customer, @RequestParam UUID quoteId) {
    return bookings.recover(customer, quoteId);
  }

  @PostMapping("/demo/payments/{id}/decline")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  @Transactional
  public void declinePremium(@RequestAttribute("customerId") UUID customer, @PathVariable UUID id) {
    var states =
        db.queryForList(
            """
            select case when card_attempts = 0 then status else 'CARD_STARTED' end
            from commerce_payment where id=? and customer_id=? and purpose='PREMIUM' for update
            """,
            String.class,
            id,
            customer);
    if (states.isEmpty()) throw new CommerceError(404, "NOT_FOUND", "Unknown Premium payment.");
    if ("CARD_STARTED".equals(states.getFirst())) throw cardAttemptStarted();
    if ("FAILED".equals(states.getFirst())) return;
    if (!"REQUIRES_ACTION".equals(states.getFirst()))
      throw new CommerceError(409, "PAYMENT_COMPLETED", "Check your membership status.");
    CheckoutAdmission.requireOpen(checkoutEnabled);
    payments.confirm(id, processor.capture(id, "demo_decline", "USD", 10000));
  }

  @PostMapping("/demo/payments/{id}/confirm")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  @Transactional
  public void complete(
      @RequestAttribute("customerId") UUID customer,
      @PathVariable UUID id,
      @RequestBody Map<String, Object> body)
      throws java.security.GeneralSecurityException {
    var rows =
        db.queryForList(
            "select * from commerce_payment where id=? and customer_id=? for update", id, customer);
    if (rows.isEmpty()) throw new CommerceError(404, "NOT_FOUND", "Unknown payment.");
    var row = rows.getFirst();
    if (body.size() != 1 || !row.get("purpose").equals(body.get("purpose")))
      throw new CommerceError(409, "PAYMENT_PURPOSE_MISMATCH", "Check the selected payment.");
    if ("FAILED".equals(row.get("status")))
      throw new CommerceError(409, "PAYMENT_DECLINED", "This payment was declined.");
    if (((Number) row.get("card_attempts")).intValue() > 0) throw cardAttemptStarted();
    if (payments.quoteExpired((UUID) row.get("booking_id"), id)) {
      var existing =
          processor
              .lookup(id, (String) row.get("provider_reference"))
              .filter(r -> "SUCCESS".equals(r.status()) && r.capturedAt() != null)
              .orElseThrow(
                  () ->
                      new CommerceError(
                          409, "QUOTE_EXPIRED", "The quote expired. Check the payment status."));
      payments.confirm(id, existing);
      return;
    }
    var startPremium =
        "PREMIUM".equals(row.get("purpose")) && "REQUIRES_ACTION".equals(row.get("status"));
    if (startPremium) CheckoutAdmission.requireOpen(checkoutEnabled);
    var result =
        processor.complete(
            id,
            (String) row.get("provider_reference"),
            (String) row.get("currency"),
            (Long) row.get("amount_minor"),
            startPremium);
    if ("AUTHORIZED".equals(result.status())) {
      payments.confirm(id, result);
      return;
    }
    if (!"SUCCESS".equals(result.status()))
      throw new CommerceError(
          409, "CAPTURE_UNVERIFIED", "Check the current payment before confirming.");
    var event =
        Map.of(
            "id",
            "evt_" + id,
            "type",
            "payment_intent.succeeded",
            "livemode",
            false,
            "account",
            result.account(),
            "data",
            Map.of(
                "object",
                Map.of(
                    "status",
                    "succeeded",
                    "id",
                    result.reference(),
                    "metadata",
                    Map.of("attemptId", id),
                    "amount_received",
                    result.amountMinor(),
                    "currency",
                    result.currency())));
    var payload = json.writeValueAsString(event);
    webhook.receive(
        payload.getBytes(StandardCharsets.UTF_8),
        Webhook.Signature.generateSignatureHeader(
            payload, secret, clock.instant().getEpochSecond()));
  }

  /** A card payment that reached Stripe is settled only by Stripe, never by the simulator. */
  private static CommerceError cardAttemptStarted() {
    return new CommerceError(
        409, "CARD_PAYMENT_STARTED", "This card payment is with the bank. Check its status.");
  }
}
