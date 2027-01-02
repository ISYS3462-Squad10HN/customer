package io.roomscanner.customer.commerce.adapters.out;

import com.stripe.StripeClient;
import com.stripe.exception.CardException;
import com.stripe.exception.InvalidRequestException;
import com.stripe.exception.StripeException;
import com.stripe.model.PaymentIntent;
import com.stripe.model.Refund;
import com.stripe.net.RequestOptions;
import com.stripe.param.PaymentIntentCaptureParams;
import com.stripe.param.PaymentIntentConfirmParams;
import com.stripe.param.PaymentIntentCreateParams;
import com.stripe.param.PaymentIntentCreateParams.AutomaticPaymentMethods;
import com.stripe.param.PaymentIntentRetrieveParams;
import com.stripe.param.PaymentIntentSearchParams;
import com.stripe.param.RefundCreateParams;
import com.stripe.param.RefundListParams;
import io.roomscanner.customer.commerce.application.DeclineReason;
import io.roomscanner.customer.commerce.application.DemoPaymentProcessor;
import java.time.Instant;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.context.annotation.Primary;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Charges a Stripe test-mode account, so no real money moves. Commerce refuses to start without a
 * test key; only the demo may fall back to its fixture ledger. The demo's payment choices map to
 * Stripe's built-in test cards, so it needs no card form.
 */
@Component
@Primary
@Profile("commerce")
@ConditionalOnExpression(
    "!'${commerce.stripe.secret-key:}'.isBlank() or !environment.matchesProfiles('commerce-demo')")
public class StripePaymentAdapter implements DemoPaymentProcessor {
  static final String LATEST_CHARGE = "latest_charge.balance_transaction";
  private static final String HELD = "requires_capture";
  private static final String ENTRY = "entry";
  private static final String CUSTOMER_CARD = "card";
  private final StripeClient stripe;
  private final String account;
  private final StripeHotelTransfers hotels;

  @Autowired
  public StripePaymentAdapter(@Value("${commerce.stripe.secret-key}") String key, JdbcTemplate db) {
    this(testModeClient(key), payment -> hotelAccount(db, payment));
  }

  StripePaymentAdapter(StripeClient stripe, Function<String, Optional<String>> hotelAccount) {
    this.stripe = stripe;
    this.account =
        StripeAccountLookup.lookup(
            () ->
                stripe
                    .v1()
                    .accounts()
                    .retrieveCurrent(
                        RequestOptions.builder()
                            .setConnectTimeout(5000)
                            .setReadTimeout(8000)
                            .setMaxNetworkRetries(0)
                            .build())
                    .getId(),
            Thread::sleep);
    this.hotels = new StripeHotelTransfers(stripe, account, hotelAccount);
  }

  private static Optional<String> hotelAccount(JdbcTemplate db, String payment) {
    return db
        .queryForList(
            """
            select h.connected_account from commerce_payment p
            join commerce_booking b on b.id=p.booking_id
            join commerce_hotel_account h on h.provider_id=b.provider_id
            where p.provider_reference=?
            """,
            String.class,
            payment)
        .stream()
        .findFirst();
  }

  private static StripeClient testModeClient(String key) {
    return testMode(key).setMaxNetworkRetries(2).build();
  }

  static StripeClient.StripeClientBuilder testMode(String key) {
    if (key == null || !key.matches("sk_test_[A-Za-z0-9_]+"))
      throw new IllegalArgumentException("Only a Stripe test-mode secret key is allowed");
    return StripeClient.builder().setApiKey(key);
  }

  @Override
  public String account() {
    return account;
  }

  @Override
  public boolean acceptsCardTokens() {
    return true;
  }

  @Override
  public Optional<String> nextActionSecret(UUID id, String reference) {
    var intent = owned(id, reference);
    return "requires_action".equals(intent.getStatus())
        ? Optional.ofNullable(intent.getClientSecret())
        : Optional.empty();
  }

  @Override
  public Result capture(UUID id, String token, String currency, long amount) {
    return charge(id, token, currency, amount, 1, PaymentIntentCreateParams.CaptureMethod.MANUAL);
  }

  @Override
  public Result capture(UUID id, String token, String currency, long amount, int attempt) {
    return charge(
        id, token, currency, amount, attempt, PaymentIntentCreateParams.CaptureMethod.AUTOMATIC);
  }

  private Result charge(
      UUID id,
      String token,
      String currency,
      long amount,
      int attempt,
      PaymentIntentCreateParams.CaptureMethod captureMethod) {
    var params =
        PaymentIntentCreateParams.builder()
            .setAmount(amount)
            .setCurrency(currency.toLowerCase(Locale.ROOT))
            .setConfirm(true)
            .setCaptureMethod(captureMethod)
            .putMetadata("attemptId", id.toString())
            .addExpand(LATEST_CHARGE);
    // A card-form token carries the customer's card; the demo choices map to Stripe test cards.
    if (token.startsWith("ctoken_"))
      // Must match the card-only form in stripeCard.ts, or Stripe refuses its token.
      params
          .setConfirmationToken(token)
          .addAllowedPaymentMethodType(PaymentIntentCreateParams.AllowedPaymentMethodType.CARD)
          .putMetadata(ENTRY, CUSTOMER_CARD);
    else
      params
          .setPaymentMethod(testCard(token))
          .setAutomaticPaymentMethods(
              AutomaticPaymentMethods.builder()
                  .setEnabled(true)
                  .setAllowRedirects(AutomaticPaymentMethods.AllowRedirects.NEVER)
                  .build());
    // Sharing the key makes Stripe refuse a second charge for the same payment.
    var key = "capture-" + id + (attempt > 1 ? "-" + attempt : "");
    PaymentIntent intent;
    try {
      intent = stripe.v1().paymentIntents().create(params.build(), idempotent(key));
    } catch (CardException declined) {
      var failed = declined.getStripeError().getPaymentIntent();
      return new Result(
          "DECLINED",
          failed == null ? null : failed.getId(),
          account,
          currency,
          amount,
          null,
          reason(declined.getCode(), declined.getDeclineCode()));
    } catch (InvalidRequestException refused) {
      if (refused.getStripeError() == null || refused.getStripeError().getPaymentIntent() == null)
        throw new NotCharged("Stripe refused the payment request");
      throw new IllegalStateException("Stripe capture unresolved", refused);
    } catch (StripeException unavailable) {
      throw new IllegalStateException("Stripe capture unresolved", unavailable);
    }
    // Reproduce a lost reply: Stripe has the charge, the caller has no evidence of it.
    if ("demo_lost".equals(token)) return new Result("PENDING", null, account, currency, amount);
    return result(intent);
  }

  @Override
  public Result collect(UUID id, String reference) {
    var intent = owned(id, reference);
    if (!HELD.equals(intent.getStatus())) return result(intent);
    try {
      return result(
          stripe
              .v1()
              .paymentIntents()
              .capture(
                  reference,
                  PaymentIntentCaptureParams.builder().addExpand(LATEST_CHARGE).build(),
                  idempotent("collect-" + id)));
    } catch (StripeException unavailable) {
      throw new IllegalStateException("Stripe collection unresolved", unavailable);
    }
  }

  @Override
  public Result cancelHold(UUID id, String reference) {
    var intent = owned(id, reference);
    if (!HELD.equals(intent.getStatus())) return result(intent);
    try {
      return result(
          stripe.v1().paymentIntents().cancel(reference, idempotent("cancel-hold-" + id)));
    } catch (StripeException unavailable) {
      throw new IllegalStateException("Stripe hold cancellation unresolved", unavailable);
    }
  }

  /**
   * Map Stripe's refusal codes to the contract reason. Fraud signals and authentication fall to
   * OTHER, so the customer never learns why a card was flagged.
   */
  static DeclineReason reason(String code, String declineCode) {
    var key = declineCode != null ? declineCode : code == null ? "" : code;
    if (key.startsWith("invalid_expiry")) return DeclineReason.INVALID_PAYMENT_DETAILS;
    return switch (key) {
      case "insufficient_funds" -> DeclineReason.INSUFFICIENT_FUNDS;
      case "expired_card" -> DeclineReason.CARD_EXPIRED;
      case "incorrect_number", "invalid_number", "incorrect_cvc", "invalid_cvc", "incorrect_zip" ->
          DeclineReason.INVALID_PAYMENT_DETAILS;
      case "card_not_supported", "currency_not_supported" ->
          DeclineReason.PAYMENT_METHOD_UNSUPPORTED;
      case "card_declined",
          "generic_decline",
          "do_not_honor",
          "call_issuer",
          "issuer_not_available",
          "no_action_taken",
          "not_permitted",
          "restricted_card",
          "transaction_not_allowed",
          "withdrawal_count_limit_exceeded",
          "card_velocity_exceeded" ->
          DeclineReason.ISSUER_DECLINED;
      default -> DeclineReason.OTHER;
    };
  }

  private static String testCard(String token) {
    return switch (token) {
      case "demo_success", "demo_lost" -> "pm_card_visa";
      case "demo_pending" -> "pm_card_authenticationRequired";
      default -> "pm_card_chargeDeclined";
    };
  }

  @Override
  public Optional<Result> lookup(UUID id, String providerReference) {
    if (providerReference != null) return Optional.of(result(owned(id, providerReference)));
    try {
      var found =
          stripe
              .v1()
              .paymentIntents()
              .search(
                  PaymentIntentSearchParams.builder()
                      .setQuery("metadata['attemptId']:'" + id + "'")
                      .build());
      // ponytail: Stripe search indexes within about a minute; absence stays "unknown", never a
      // decline. Only one complete match may settle an unbound attempt; none, several or a
      // partial page reconcile.
      if (found.getData().size() != 1
          || !Boolean.FALSE.equals(found.getHasMore())
          || found.getNextPage() != null) {
        return Optional.empty();
      }
      return Optional.of(result(owned(id, found.getData().getFirst().getId())));
    } catch (StripeException unavailable) {
      throw new IllegalStateException("Stripe lookup unresolved", unavailable);
    }
  }

  @Override
  public Result settle(UUID id, String operation, String original, String currency, long amount) {
    if (!"REFUND".equals(operation))
      return hotels.settle(id, operation, original, currency, amount);
    try {
      var refund =
          stripe
              .v1()
              .refunds()
              .create(
                  RefundCreateParams.builder()
                      .setPaymentIntent(original)
                      .setAmount(amount)
                      .putMetadata("actionId", id.toString())
                      .build(),
                  idempotent("refund-" + id));
      return refundResult(refund);
    } catch (StripeException unavailable) {
      throw new IllegalStateException("Stripe refund unresolved", unavailable);
    }
  }

  @Override
  public Optional<Result> lookupRefund(UUID actionId, String original) {
    try {
      var query = RefundListParams.builder().setPaymentIntent(original).setLimit(100L);
      Refund match = null;
      boolean ambiguous = false;
      var cursors = new java.util.HashSet<String>();
      while (true) {
        var page = stripe.v1().refunds().list(query.build());
        for (var refund : page.getData()) {
          if (!original.equals(refund.getPaymentIntent())
              || refund.getMetadata() == null
              || !actionId.toString().equals(refund.getMetadata().get("actionId"))) {
            // This is a full-refund-only flow. A foreign or unmatched record is not safe
            // evidence to relabel or recreate an action, even beside an apparent match.
            ambiguous = true;
            continue;
          }
          if (match != null) ambiguous = true;
          match = refund;
        }
        if (Boolean.FALSE.equals(page.getHasMore())) {
          return ambiguous ? Optional.empty() : Optional.ofNullable(match).map(this::refundResult);
        }
        if (page.getHasMore() == null || page.getData().isEmpty()) return Optional.empty();
        String cursor = page.getData().getLast().getId();
        if (cursor == null || cursor.isBlank() || !cursors.add(cursor)) return Optional.empty();
        query.setStartingAfter(cursor);
      }
    } catch (StripeException | RuntimeException unavailable) {
      throw new IllegalStateException("Stripe refund lookup unavailable", unavailable);
    }
  }

  @Override
  public Optional<Result> lookupTransfer(
      UUID actionId, String operation, String original, String known) {
    return hotels.lookup(actionId, operation, original, known);
  }

  private Result refundResult(Refund refund) {
    var status =
        switch (refund.getStatus()) {
          case "succeeded" -> "SUCCESS";
          case "failed", "canceled" -> "FAILED";
          default -> "PENDING";
        };
    return new Result(
        status,
        refund.getId(),
        account,
        refund.getCurrency().toUpperCase(Locale.ROOT),
        refund.getAmount());
  }

  @Override
  public Result complete(
      UUID id, String reference, String currency, long amount, boolean startPremium) {
    if (startPremium) return capture(id, "demo_success", currency, amount, 1);
    if (reference == null) return new Result("PENDING", null, account, currency, amount);
    var intent = owned(id, reference);
    // Only the customer's own bank check can finish a card-form payment; never swap in a test card.
    if (!"requires_action".equals(intent.getStatus())
        || CUSTOMER_CARD.equals(intent.getMetadata().get(ENTRY))) return result(intent);
    try {
      return result(
          stripe
              .v1()
              .paymentIntents()
              .confirm(
                  reference,
                  PaymentIntentConfirmParams.builder()
                      .setPaymentMethod("pm_card_visa")
                      .addExpand(LATEST_CHARGE)
                      .build(),
                  idempotent("complete-" + id)));
    } catch (StripeException unavailable) {
      throw new IllegalStateException("Stripe confirmation unresolved", unavailable);
    }
  }

  @Override
  public Instant capturedAt(UUID id, String reference) {
    try {
      return result(owned(id, reference)).capturedAt();
    } catch (IllegalStateException unverified) {
      return null;
    }
  }

  /** Retrieve a payment and prove it belongs to this attempt before trusting it. */
  private PaymentIntent owned(UUID id, String reference) {
    PaymentIntent intent;
    try {
      intent =
          stripe
              .v1()
              .paymentIntents()
              .retrieve(
                  reference,
                  PaymentIntentRetrieveParams.builder().addExpand(LATEST_CHARGE).build());
    } catch (StripeException unavailable) {
      throw new IllegalStateException("Stripe payment unavailable", unavailable);
    }
    if (!id.toString().equals(intent.getMetadata().get("attemptId")))
      throw new IllegalStateException("Stripe payment belongs to another attempt");
    return intent;
  }

  private Result result(PaymentIntent intent) {
    var currency = intent.getCurrency().toUpperCase(Locale.ROOT);
    var status =
        switch (intent.getStatus()) {
          case "succeeded" -> "SUCCESS";
          case HELD -> "AUTHORIZED";
          case "requires_payment_method", "canceled" -> "DECLINED";
          default -> "PENDING";
        };
    if ("SUCCESS".equals(status) && !intent.getAmount().equals(intent.getAmountReceived()))
      throw new IllegalStateException("Stripe captured a different amount");
    var charge = intent.getLatestChargeObject();
    // Authorization can precede a bank check. Use the completed ledger entry as an upper bound.
    var entry =
        charge != null && Boolean.TRUE.equals(charge.getCaptured())
            ? charge.getBalanceTransactionObject()
            : null;
    var capturedAt =
        "SUCCESS".equals(status) && entry != null && entry.getCreated() != null
            ? Instant.ofEpochSecond(entry.getCreated())
            : null;
    var error = intent.getLastPaymentError();
    var decline =
        "DECLINED".equals(status) && error != null
            ? reason(error.getCode(), error.getDeclineCode())
            : null;
    return new Result(
        status, intent.getId(), account, currency, intent.getAmount(), capturedAt, decline);
  }

  private static RequestOptions idempotent(String key) {
    return RequestOptions.builder().setIdempotencyKey(key).build();
  }
}
