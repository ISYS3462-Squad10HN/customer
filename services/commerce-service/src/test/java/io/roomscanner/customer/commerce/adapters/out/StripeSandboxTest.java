package io.roomscanner.customer.commerce.adapters.out;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/** External calls require explicit opt-in even on machines with test keys configured. */
@EnabledIfEnvironmentVariable(named = "RUN_STRIPE_SANDBOX", matches = "true")
@EnabledIfEnvironmentVariable(named = "STRIPE_SECRET_KEY", matches = "sk_test_.+")
class StripeSandboxTest {
  private final StripePaymentAdapter stripe =
      new StripePaymentAdapter(System.getenv("STRIPE_SECRET_KEY"));

  @Test
  void approvedUsdPaymentIsCapturedAndRefunded() {
    var attempt = UUID.randomUUID();
    var paid = stripe.capture(attempt, "demo_success", "USD", 25950);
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
    var paid = stripe.capture(UUID.randomUUID(), "demo_success", "KRW", 207200);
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
    assertThat(done.status()).isEqualTo("SUCCESS");
  }

  @Test
  void retryingACaptureNeverChargesTwice() {
    var attempt = UUID.randomUUID();
    var first = stripe.capture(attempt, "demo_success", "USD", 25950);
    var again = stripe.capture(attempt, "demo_success", "USD", 25950);
    assertThat(again.reference()).isEqualTo(first.reference());
  }
}
