package io.roomscanner.customer.commerce.adapters.in;

import com.stripe.exception.SignatureVerificationException;
import com.stripe.net.Webhook;
import io.roomscanner.customer.commerce.CommerceError;
import io.roomscanner.customer.commerce.application.BookingPaymentService;
import io.roomscanner.customer.commerce.application.DemoPaymentProcessor;
import io.roomscanner.customer.commerce.application.PaymentPort;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.Locale;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.json.JsonMapper;

@RestController
@Profile("commerce")
public class StripeWebhookController {
  private final String secret;
  private final BookingPaymentService payments;
  private final DemoPaymentProcessor processor;
  private final JdbcTemplate db;
  private final Clock clock;
  private final JsonMapper json = JsonMapper.builder().build();

  public StripeWebhookController(
      @Value("${commerce.webhook.secret}") String secret,
      BookingPaymentService payments,
      DemoPaymentProcessor processor,
      JdbcTemplate db,
      Clock clock) {
    if (secret.isBlank()) throw new IllegalArgumentException("Webhook secret required");
    this.secret = secret;
    this.payments = payments;
    this.processor = processor;
    this.db = db;
    this.clock = clock;
  }

  @PostMapping("/webhooks/payments/stripe")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  @Transactional
  public void receive(@RequestBody byte[] body, @RequestHeader("Stripe-Signature") String header) {
    var payload = new String(body, StandardCharsets.UTF_8);
    try {
      if (!Webhook.Signature.verifyHeader(payload, header, secret, 300, clock))
        throw new IllegalArgumentException();
    } catch (SignatureVerificationException | RuntimeException invalid) {
      throw new CommerceError(401, "INVALID_SIGNATURE", "Invalid webhook signature.");
    }
    var event = json.readTree(payload);
    if (!"payment_intent.succeeded".equals(event.path("type").asString(""))) return;
    var obj = event.path("data").path("object");
    var id = event.path("id").asString("");
    if (id.isBlank()
        || !event.path("livemode").isBoolean()
        || event.path("livemode").asBoolean()
        || !"succeeded".equals(obj.path("status").asString(""))
        || !obj.path("amount_received").isIntegralNumber()) throw new IllegalArgumentException();
    if (!obj.path("metadata").has("attemptId")) return;
    var attempt = UUID.fromString(obj.path("metadata").path("attemptId").asString(""));
    if (db.update(
            "insert into commerce_inbox(source,event_id) values('stripe',?) on conflict do nothing",
            id)
        == 0) return;
    var reference = obj.path("id").asString("");
    if (reference.isBlank()) throw new IllegalArgumentException();
    var currency = obj.path("currency").asString("").toUpperCase(Locale.ROOT);
    var amount = obj.path("amount_received").asLong();
    // Direct Stripe events omit the Connect account. Verify the original intent in our account.
    if (!event.has("account")) {
      var capture =
          processor
              .lookup(attempt, reference)
              .filter(result -> "SUCCESS".equals(result.status()) && result.capturedAt() != null)
              .orElseThrow(
                  () ->
                      new CommerceError(
                          503, "CAPTURE_UNVERIFIED", "Payment verification pending."));
      if (!reference.equals(capture.reference())
          || !currency.equals(capture.currency())
          || amount != capture.amountMinor())
        throw new CommerceError(409, "PAYMENT_MISMATCH", "Payment details do not match.");
      payments.confirmSignedWebhook(attempt, capture);
      return;
    }
    payments.confirmSignedWebhook(
        attempt,
        new PaymentPort.Result(
            "SUCCESS",
            reference,
            event.path("account").asString(""),
            currency,
            amount,
            processor.capturedAt(attempt, reference)));
  }
}
