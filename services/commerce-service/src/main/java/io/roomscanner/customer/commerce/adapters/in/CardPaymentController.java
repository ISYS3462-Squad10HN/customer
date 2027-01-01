package io.roomscanner.customer.commerce.adapters.in;

import io.roomscanner.customer.commerce.CommerceError;
import io.roomscanner.customer.commerce.application.BookingPaymentService;
import io.roomscanner.customer.commerce.application.CheckoutAdmission;
import io.roomscanner.customer.commerce.application.DemoPaymentProcessor;
import io.roomscanner.customer.commerce.application.PaymentPort;
import io.roomscanner.customer.commerce.application.PremiumCheckoutDestination;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

/**
 * Card entry with Stripe's Payment Element. The browser sends only a one-time confirmation token;
 * the amount and currency always come from the customer's own order.
 */
@RestController
@Profile("commerce")
public class CardPaymentController {
  static final String CARD_TOKEN = "ctoken_[A-Za-z0-9_]{1,190}";
  private final DemoPaymentProcessor processor;
  private final BookingPaymentService payments;
  private final JdbcTemplate db;
  private final String publishableKey;
  private final PremiumCheckoutDestination premiumCheckout;

  @Value("${commerce.checkout.enabled:true}")
  private boolean checkoutEnabled = true;

  public CardPaymentController(
      DemoPaymentProcessor processor,
      BookingPaymentService payments,
      JdbcTemplate db,
      @Value("${commerce.stripe.publishable-key:}") String publishableKey,
      PremiumCheckoutDestination premiumCheckout) {
    this.processor = processor;
    this.payments = payments;
    this.db = db;
    this.publishableKey = publishableKey;
    this.premiumCheckout = premiumCheckout;
  }

  private boolean cardInputAvailable() {
    return processor.acceptsCardTokens()
        && publishableKey != null
        && publishableKey.matches("pk_test_[A-Za-z0-9_]+");
  }

  /** The page shows the card form only when a test-mode key is set and Stripe takes payments. */
  @GetMapping("/payments/config")
  public Map<String, Object> config() {
    var usable = cardInputAvailable();
    var config = new HashMap<String, Object>();
    config.put("publishableKey", usable ? publishableKey : null);
    config.put("premiumCheckoutOrigin", usable ? premiumCheckout.normalOrigin() : null);
    return config;
  }

  @PostMapping("/payments/{id}/card")
  public Map<String, Object> payPremium(
      @RequestAttribute("customerId") UUID customer,
      @PathVariable UUID id,
      @RequestBody Map<String, Object> body) {
    if (body.size() != 1
        || !(body.get("paymentMethodToken") instanceof String token)
        || !token.matches(CARD_TOKEN))
      throw new CommerceError(400, "VALIDATION_FAILED", "Enter your card details again.");
    var order = premiumOrder(customer, id);
    if (!"REQUIRES_ACTION".equals(order.get("status")))
      return Map.of("status", order.get("status"));
    boolean started = order.get("capture_started_at") != null;
    if (!started) {
      premiumCheckout.requireAvailable();
      if (!cardInputAvailable())
        throw new CommerceError(409, "CARD_PAYMENTS_OFF", "Card payments are not available here.");
    }
    try {
      // A recorded attempt permits reconciliation only, even if its claim changes concurrently.
      var attempt = started ? 0 : claimCapture(id);
      if (attempt > 0) payments.confirm(id, capture(id, token, order, attempt));
      // An earlier attempt may have charged the card. Find it; never charge a second time.
      else
        payments.confirm(
            id,
            processor
                .lookup(id, (String) order.get("provider_reference"))
                .orElseThrow(CardPaymentController::unknownOutcome));
    } catch (IllegalStateException unresolved) {
      throw unknownOutcome();
    }
    return Map.of("status", premiumOrder(customer, id).get("status"));
  }

  private PaymentPort.Result capture(
      UUID id, String token, Map<String, Object> order, int attempt) {
    try {
      return processor.capture(
          id, token, (String) order.get("currency"), (Long) order.get("amount_minor"), attempt);
    } catch (PaymentPort.NotCharged refused) {
      // Stripe proved nothing was charged, so the customer may try again with fresh details.
      db.update(
          "update commerce_payment set capture_started_at=null where id=? and status='REQUIRES_ACTION'",
          id);
      throw new CommerceError(400, "VALIDATION_FAILED", "Enter your card details again.");
    }
  }

  /**
   * Only one request at a time may send a charge; it is recorded before Stripe is contacted.
   *
   * @return this card attempt's number, or 0 when an earlier attempt still holds the payment
   */
  private int claimCapture(UUID id) {
    if (!checkoutEnabled) {
      var started =
          db.queryForObject(
              "select capture_started_at is not null from commerce_payment where id=?",
              Boolean.class,
              id);
      if (Boolean.TRUE.equals(started)) return 0;
      CheckoutAdmission.requireOpen(false);
    }
    var claimed =
        db.queryForList(
            """
            update commerce_payment
            set capture_started_at=now(), processor_account=?, card_attempts=card_attempts+1
            where id=? and status='REQUIRES_ACTION' and capture_started_at is null
            returning card_attempts
            """,
            Integer.class,
            processor.account(),
            id);
    return claimed.isEmpty() ? 0 : claimed.getFirst();
  }

  @GetMapping("/payments/{id}/next-action")
  public Map<String, Object> nextAction(
      @RequestAttribute("customerId") UUID customer, @PathVariable UUID id) {
    var payment = payment(customer, id);
    var reference = (String) payment.get("provider_reference");
    if (!active(payment)
        || reference == null
        || payments.quoteExpired((UUID) payment.get("booking_id"), id)) return Map.of();
    try {
      return processor
          .nextActionSecret(id, reference)
          .<Map<String, Object>>map(secret -> Map.of("clientSecret", secret))
          .orElseGet(Map::of);
    } catch (IllegalStateException unresolved) {
      throw unknownOutcome();
    }
  }

  private static boolean active(Map<String, Object> payment) {
    return "PROCESSING".equals(payment.get("status"))
        || "REQUIRES_ACTION".equals(payment.get("status"));
  }

  /** After the bank challenge, read the outcome from Stripe rather than from the browser. */
  @PostMapping("/payments/{id}/verify")
  public Map<String, Object> verify(
      @RequestAttribute("customerId") UUID customer,
      @PathVariable UUID id,
      @RequestBody(required = false) Map<String, Object> body) {
    if (body != null && !body.isEmpty())
      throw new CommerceError(400, "VALIDATION_FAILED", "Check this payment again.");
    return verify(customer, id);
  }

  // The browser never supplies outcome or reference evidence.
  Map<String, Object> verify(UUID customer, UUID id) {
    var payment = payment(customer, id);
    if (!active(payment)) return Map.of("status", payment.get("status"));
    var reference = (String) payment.get("provider_reference");
    if (reference == null && payment.get("capture_started_at") == null)
      throw new CommerceError(409, "PAYMENT_NOT_STARTED", "This payment has not started yet.");
    try {
      processor.lookup(id, reference).ifPresent(result -> payments.confirm(id, result));
    } catch (IllegalStateException unresolved) {
      throw unknownOutcome();
    }
    return Map.of(
        "status",
        db.queryForObject("select status from commerce_payment where id=?", String.class, id));
  }

  private Map<String, Object> premiumOrder(UUID customer, UUID id) {
    var rows =
        db.queryForList(
            """
            select status,currency,amount_minor,provider_reference,capture_started_at from commerce_payment
            where id=? and customer_id=? and purpose='PREMIUM'
            """,
            id,
            customer);
    if (rows.isEmpty()) throw new CommerceError(404, "NOT_FOUND", "Unknown Premium payment.");
    return rows.getFirst();
  }

  private Map<String, Object> payment(UUID customer, UUID id) {
    var rows =
        db.queryForList(
            "select status,provider_reference,booking_id,capture_started_at from commerce_payment where id=? and customer_id=?",
            id,
            customer);
    if (rows.isEmpty()) throw new CommerceError(404, "NOT_FOUND", "Unknown payment.");
    return rows.getFirst();
  }

  private static CommerceError unknownOutcome() {
    return new CommerceError(
        503,
        "PAYMENT_UNVERIFIED",
        "We couldn't confirm the payment with the bank yet. Check its status before paying again.");
  }
}
