package io.roomscanner.customer.commerce.adapters.out;

import static org.assertj.core.api.Assertions.assertThat;

import com.stripe.StripeClient;
import com.stripe.exception.StripeException;
import com.stripe.param.ConfirmationTokenCreateParams;
import io.roomscanner.customer.commerce.application.PaymentPort;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/** External calls require explicit opt-in even on machines with test keys configured. */
@EnabledIfEnvironmentVariable(named = "RUN_STRIPE_SANDBOX", matches = "true")
@EnabledIfEnvironmentVariable(named = "STRIPE_SECRET_KEY", matches = "sk_test_.+")
class StripeSandboxTest {
  private final StripePaymentAdapter stripe =
      new StripePaymentAdapter(
          new StripeClient(System.getenv("STRIPE_SECRET_KEY")),
          payment -> Optional.ofNullable(System.getenv("STRIPE_TEST_HOTEL_ACCOUNT")));

  /** Hold and then collect a booking payment, as Commerce does. */
  private PaymentPort.Result pay(UUID attempt, String token, String currency, long amount) {
    var held = stripe.capture(attempt, token, currency, amount);
    assertThat(held.status()).isEqualTo("AUTHORIZED");
    assertThat(held.capturedAt()).isNull();
    return stripe.collect(attempt, held.reference());
  }

  /** Stands in for the browser's Payment Element: a test-mode confirmation token for a card. */
  private static String cardToken(String testCard) throws StripeException {
    return new StripeClient(System.getenv("STRIPE_SECRET_KEY"))
        .v1()
        .testHelpers()
        .confirmationTokens()
        .create(ConfirmationTokenCreateParams.builder().setPaymentMethod(testCard).build())
        .getId();
  }

  @Test
  void customersCardTokenIsCharged() throws StripeException {
    var paid = stripe.capture(UUID.randomUUID(), cardToken("pm_card_visa"), "USD", 10000, 1);
    assertThat(paid.status()).isEqualTo("SUCCESS");
    assertThat(paid.capturedAt()).isNotNull();
  }

  @Test
  void customersBankCheckIsOfferedAndNeverFinishedWithATestCard() throws StripeException {
    var attempt = UUID.randomUUID();
    var pending =
        stripe.capture(attempt, cardToken("pm_card_authenticationRequired"), "USD", 10000);
    assertThat(pending.status()).isEqualTo("PENDING");
    assertThat(stripe.nextActionSecret(attempt, pending.reference())).isPresent();
    assertThat(stripe.complete(attempt, pending.reference(), "USD", 10000, false).status())
        .isEqualTo("PENDING");
  }

  @Test
  void approvedUsdPaymentIsCapturedAndRefunded() {
    var attempt = UUID.randomUUID();
    var paid = pay(attempt, "demo_success", "USD", 25950);
    assertThat(paid.status()).isEqualTo("SUCCESS");
    assertThat(paid.capturedAt()).isNotNull();
    assertThat(stripe.lookup(attempt, paid.reference()).orElseThrow().status())
        .isEqualTo("SUCCESS");
    assertThat(stripe.capturedAt(attempt, paid.reference())).isEqualTo(paid.capturedAt());

    var action = UUID.randomUUID();
    var refund = stripe.settle(action, "REFUND", paid.reference(), "USD", 25950);
    assertThat(refund.status()).isIn("SUCCESS", "PENDING");
    assertThat(refund.reference()).startsWith("re_");
    assertThat(stripe.lookupRefund(action, paid.reference()).orElseThrow().reference())
        .isEqualTo(refund.reference());
  }

  @Test
  void wholeWonPaymentIsCaptured() {
    var paid = pay(UUID.randomUUID(), "demo_success", "KRW", 207200);
    assertThat(paid.status()).isEqualTo("SUCCESS");
    assertThat(paid.currency()).isEqualTo("KRW");
    assertThat(paid.amountMinor()).isEqualTo(207200);
  }

  @Test
  void declinedCardIsADecline() {
    var declined = stripe.capture(UUID.randomUUID(), "demo_decline", "USD", 25950);
    assertThat(declined.status()).isEqualTo("DECLINED");
    assertThat(declined.reference()).startsWith("pi_");
  }

  @Test
  void pendingPaymentCompletesWhenTheProviderConfirms() {
    var attempt = UUID.randomUUID();
    var pending = stripe.capture(attempt, "demo_pending", "USD", 25950);
    assertThat(pending.status()).isEqualTo("PENDING");
    var done = stripe.complete(attempt, pending.reference(), "USD", 25950, false);
    assertThat(done.status()).isEqualTo("AUTHORIZED");
    assertThat(stripe.collect(attempt, pending.reference()).status()).isEqualTo("SUCCESS");
  }

  @Test
  void retryingACaptureNeverChargesTwice() {
    var attempt = UUID.randomUUID();
    var first = stripe.capture(attempt, "demo_success", "USD", 25950);
    var again = stripe.capture(attempt, "demo_success", "USD", 25950);
    assertThat(again.reference()).isEqualTo(first.reference());
  }

  @Test
  void anUnusedHoldIsCancelled() {
    var attempt = UUID.randomUUID();
    var held = stripe.capture(attempt, "demo_success", "USD", 25950);
    assertThat(stripe.cancelHold(attempt, held.reference()).status()).isEqualTo("DECLINED");
  }

  /** Needs a test-mode connected account with transfers active, in the platform's currency. */
  @Test
  @EnabledIfEnvironmentVariable(named = "STRIPE_TEST_HOTEL_ACCOUNT", matches = "acct_.+")
  void aCollectedPaymentIsTransferredToTheHotelAndTakenBack() {
    var paid = pay(UUID.randomUUID(), "demo_success", "USD", 25950);
    var release = UUID.randomUUID();
    var sent = stripe.settle(release, "RELEASE", paid.reference(), "USD", 25950);
    assertThat(sent.status()).isEqualTo("SUCCESS");
    assertThat(stripe.lookupTransfer(release, "RELEASE", paid.reference())).contains(sent);

    var refund = UUID.randomUUID();
    var reversed = stripe.settle(refund, "REVERSAL", sent.reference(), "USD", 25950);
    assertThat(reversed.status()).isEqualTo("SUCCESS");
    assertThat(stripe.lookupTransfer(refund, "REVERSAL", sent.reference())).contains(reversed);
  }
}
