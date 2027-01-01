package io.roomscanner.customer.commerce.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.roomscanner.customer.commerce.CommerceError;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class PremiumCheckoutDestinationTest {
  private final UUID payment = UUID.randomUUID();

  @Test
  void defaultOffAndDemoDoNotAdvertiseNormalCheckout() {
    var closed = new PremiumCheckoutDestination("", false);
    assertThat(closed.normalOrigin()).isNull();
    assertThatThrownBy(() -> closed.checkoutUrl(payment))
        .isInstanceOfSatisfying(
            CommerceError.class, error -> assertThat(error.status()).isEqualTo(503));
    var demo = new PremiumCheckoutDestination("https://portal.example", true);
    assertThat(demo.normalOrigin()).isNull();
    assertThat(demo.checkoutUrl(payment)).isEqualTo("/account/premium?paymentId=" + payment);
  }

  @Test
  void configuredOriginCreatesOnlyTheBoundAbsolutePaymentPage() {
    var configured = new PremiumCheckoutDestination("https://portal.example", false);
    assertThat(configured.normalOrigin()).isEqualTo("https://portal.example");
    assertThat(configured.checkoutUrl(payment))
        .isEqualTo("https://portal.example/account/premium?paymentId=" + payment);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "http://portal.example",
        "https://portal.example/",
        "https://portal.example/checkout",
        "https://portal.example?next=other",
        "https://portal.example#return",
        "https://user@portal.example",
        "https://portal.example:443",
        "https://portal.example:65536"
      })
  void rejectsAnythingButACanonicalHttpsOrigin(String value) {
    assertThatThrownBy(() -> new PremiumCheckoutDestination(value, false))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
