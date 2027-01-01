package io.roomscanner.customer.commerce.adapters.in;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.stripe.net.Webhook;
import io.roomscanner.customer.commerce.CommerceDatabaseTest;
import io.roomscanner.customer.commerce.CommerceError;
import io.roomscanner.customer.commerce.Ids;
import io.roomscanner.customer.commerce.application.BookingPaymentService;
import io.roomscanner.customer.commerce.application.CommerceOutbox;
import io.roomscanner.customer.commerce.application.DemoPaymentProcessor;
import io.roomscanner.customer.commerce.application.PaymentPort;
import io.roomscanner.customer.commerce.application.PremiumCheckoutDestination;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class CardPaymentControllerTest extends CommerceDatabaseTest {
  final UUID customer = Ids.next();
  final UUID premium = Ids.next();
  final Instant now = Instant.parse("2026-12-20T00:00:00Z");
  final DemoPaymentProcessor processor = mock(DemoPaymentProcessor.class);
  final CommerceOutbox outbox = mock(CommerceOutbox.class);
  CardPaymentController controller;
  BookingPaymentService payments;

  PaymentPort.Result result(String status, String reference) {
    return new PaymentPort.Result(
        status,
        reference,
        "acct_test",
        "USD",
        10000,
        "SUCCESS".equals(status) ? now.minusSeconds(1) : null);
  }

  String status() {
    return jdbc.queryForObject(
        "select status from commerce_payment where id=?", String.class, premium);
  }

  @BeforeEach
  void premiumAwaitingPayment() {
    when(processor.account()).thenReturn("acct_test");
    when(processor.acceptsCardTokens()).thenReturn(true);
    payments =
        new BookingPaymentService(jdbc, tx, processor, outbox, Clock.fixed(now, ZoneOffset.UTC));
    controller =
        new CardPaymentController(
            processor,
            payments,
            jdbc,
            "pk_test_public",
            new PremiumCheckoutDestination("https://portal.example", false));
    jdbc.update(
        """
        insert into commerce_payment(id,customer_id,purpose,status,currency,amount_minor)
        values(?,?,'PREMIUM','REQUIRES_ACTION','USD',10000)
        """,
        premium,
        customer);
  }

  @Test
  void simulatorCannotSettleACardAttemptWhoseReplyWasLost() {
    when(processor.capture(any(), any(), any(), anyLong(), anyInt()))
        .thenThrow(new IllegalStateException("reply lost"));
    assertThatThrownBy(
            () ->
                controller.payPremium(
                    customer, premium, Map.of("paymentMethodToken", "ctoken_lost")))
        .isInstanceOf(CommerceError.class);
    var demo =
        new DemoPaymentController(
            "whsec_test", null, null, null, processor, jdbc, Clock.fixed(now, ZoneOffset.UTC));

    assertThatThrownBy(() -> demo.complete(customer, premium, Map.of("purpose", "PREMIUM")))
        .isInstanceOfSatisfying(CommerceError.class, e -> assertThat(e.status()).isEqualTo(409));
    assertThatThrownBy(() -> demo.declinePremium(customer, premium))
        .isInstanceOfSatisfying(CommerceError.class, e -> assertThat(e.status()).isEqualTo(409));
    verify(processor, never()).complete(any(), any(), any(), anyLong(), anyBoolean());
    verify(processor, times(1)).capture(any(), any(), any(), anyLong(), anyInt());
    assertThat(status()).isEqualTo("REQUIRES_ACTION");
    assertThat(payments.read(customer, premium)).containsEntry("cardAttemptPending", true);
    when(processor.lookup(premium, null)).thenReturn(Optional.of(result("SUCCESS", "pi_found")));
    assertThat(controller.verify(customer, premium)).containsEntry("status", "REQUIRES_ACTION");
    assertThat(payments.read(customer, premium)).containsEntry("cardAttemptPending", true);
    verifyNoInteractions(outbox);
    verify(processor, times(1)).capture(any(), any(), any(), anyLong(), anyInt());
  }

  @Test
  void cardStripeRefusedBeforeChargingCanBeRetriedWithFreshDetails() {
    when(processor.capture(premium, "ctoken_expired", "USD", 10000, 1))
        .thenThrow(new PaymentPort.NotCharged("token expired"));
    when(processor.capture(premium, "ctoken_fresh", "USD", 10000, 2))
        .thenReturn(result("SUCCESS", "pi_fresh"));

    assertThatThrownBy(
            () ->
                controller.payPremium(
                    customer, premium, Map.of("paymentMethodToken", "ctoken_expired")))
        .isInstanceOfSatisfying(CommerceError.class, e -> assertThat(e.status()).isEqualTo(400));
    assertThat(status()).isEqualTo("REQUIRES_ACTION");
    assertThat(payments.read(customer, premium)).containsEntry("cardAttemptPending", false);

    assertThat(
            controller.payPremium(customer, premium, Map.of("paymentMethodToken", "ctoken_fresh")))
        .containsEntry("status", "REQUIRES_ACTION");
    assertThat(payments.read(customer, premium)).containsEntry("cardAttemptPending", true);
    verify(processor, never()).lookup(any(), any());
  }

  @Test
  void simulatorCannotChargePremiumOnceACardAttemptWasMade() {
    when(processor.capture(premium, "ctoken_expired", "USD", 10000, 1))
        .thenThrow(new PaymentPort.NotCharged("token expired"));
    assertThatThrownBy(
            () ->
                controller.payPremium(
                    customer, premium, Map.of("paymentMethodToken", "ctoken_expired")))
        .isInstanceOf(CommerceError.class);
    var demo =
        new DemoPaymentController(
            "whsec_test", null, null, null, processor, jdbc, Clock.fixed(now, ZoneOffset.UTC));

    assertThatThrownBy(() -> demo.complete(customer, premium, Map.of("purpose", "PREMIUM")))
        .isInstanceOfSatisfying(CommerceError.class, e -> assertThat(e.status()).isEqualTo(409));
    assertThatThrownBy(() -> demo.declinePremium(customer, premium))
        .isInstanceOfSatisfying(CommerceError.class, e -> assertThat(e.status()).isEqualTo(409));
    verify(processor, never()).complete(any(), any(), any(), anyLong(), anyBoolean());
    verify(processor, never()).capture(any(), any(), any(), anyLong());
  }

  @Test
  void pageGetsThePublishableKeyOnlyWhenPaymentsGoToStripe() {
    assertThat(controller.config())
        .containsEntry("publishableKey", "pk_test_public")
        .containsEntry("premiumCheckoutOrigin", "https://portal.example");

    when(processor.acceptsCardTokens()).thenReturn(false);
    assertThat(controller.config())
        .containsEntry("publishableKey", null)
        .containsEntry("premiumCheckoutOrigin", null);

    var unset =
        new CardPaymentController(
            processor,
            payments,
            jdbc,
            " ",
            new PremiumCheckoutDestination("https://portal.example", false));
    when(processor.acceptsCardTokens()).thenReturn(true);
    assertThat(unset.config()).containsEntry("publishableKey", null);
  }

  @Test
  void configuredCardInputWithoutPremiumOriginCannotStartThePremiumCard() {
    var observedDb = spy(jdbc);
    var closed =
        new CardPaymentController(
            processor,
            payments,
            observedDb,
            "pk_test_public",
            new PremiumCheckoutDestination("", false));
    assertThat(closed.config())
        .containsEntry("publishableKey", "pk_test_public")
        .containsEntry("premiumCheckoutOrigin", null);
    assertThatThrownBy(
            () ->
                closed.payPremium(
                    customer, premium, Map.of("paymentMethodToken", "ctoken_fixture")))
        .isInstanceOfSatisfying(
            CommerceError.class, error -> assertThat(error.status()).isEqualTo(503));
    verify(observedDb, never()).queryForList(anyString(), eq(Integer.class), any(), any());
    verify(processor, never()).capture(any(), any(), any(), anyLong(), anyInt());
    verify(processor, never()).lookup(any(), any());
    assertThat(
            jdbc.queryForObject(
                "select capture_started_at is null and card_attempts=0 from commerce_payment where id=?",
                Boolean.class,
                premium))
        .isTrue();
  }

  @Test
  void disabledPremiumOriginReconcilesOriginalAttemptWithoutClaimingAnother() {
    jdbc.update(
        "update commerce_payment set capture_started_at=now(),card_attempts=1 where id=?", premium);
    var observedDb = spy(jdbc);
    var closed =
        new CardPaymentController(
            processor,
            payments,
            observedDb,
            "pk_test_public",
            new PremiumCheckoutDestination("", false));
    when(processor.lookup(premium, null))
        .thenReturn(Optional.of(result("SUCCESS", "pi_recovered")));

    assertThat(closed.payPremium(customer, premium, Map.of("paymentMethodToken", "ctoken_retry")))
        .containsEntry("status", "REQUIRES_ACTION");
    verify(observedDb, never()).queryForList(anyString(), eq(Integer.class), any(), any());
    verify(processor).lookup(premium, null);
    verify(processor, never()).capture(any(), any(), any(), anyLong(), anyInt());
    assertThat(
            jdbc.queryForObject(
                "select card_attempts from commerce_payment where id=?", Integer.class, premium))
        .isEqualTo(1);
    verifyNoInteractions(outbox);
  }

  @Test
  void aLivePublishableKeyIsNeverServed() {
    var live =
        new CardPaymentController(
            processor,
            payments,
            jdbc,
            "pk_live_public",
            new PremiumCheckoutDestination("https://portal.example", false));
    assertThat(live.config()).containsEntry("publishableKey", null);
  }

  @Test
  void absentMalformedOrLivePublishableKeyCannotClaimANewCardAttempt() {
    for (String key : new String[] {"", " ", "pk_test_", "pk_live_public", "pk_test_bad key"}) {
      var closed =
          new CardPaymentController(
              processor,
              payments,
              jdbc,
              key,
              new PremiumCheckoutDestination("https://portal.example", false));
      assertThat(closed.config()).containsEntry("publishableKey", null);
      assertThatThrownBy(
              () -> closed.payPremium(customer, premium, Map.of("paymentMethodToken", "ctoken_ok")))
          .isInstanceOfSatisfying(CommerceError.class, e -> assertThat(e.status()).isEqualTo(409));
      assertThat(
              jdbc.queryForObject(
                  "select capture_started_at is null and card_attempts=0 from commerce_payment where id=?",
                  Boolean.class,
                  premium))
          .isTrue();
    }
    verify(processor, never()).capture(any(), any(), any(), anyLong(), anyInt());
  }

  @Test
  void missingPublishableKeyStillAllowsOriginalAttemptRecoveryOnly() {
    jdbc.update("update commerce_payment set capture_started_at=now() where id=?", premium);
    var closed =
        new CardPaymentController(
            processor,
            payments,
            jdbc,
            "",
            new PremiumCheckoutDestination("https://portal.example", false));
    when(processor.lookup(premium, null))
        .thenReturn(Optional.of(result("SUCCESS", "pi_recovered")));
    assertThat(closed.payPremium(customer, premium, Map.of("paymentMethodToken", "ctoken_retry")))
        .containsEntry("status", "REQUIRES_ACTION");
    verify(processor, never()).capture(any(), any(), any(), anyLong(), anyInt());
    verify(processor).lookup(premium, null);
  }

  @Test
  void terminalPaymentDoesNotExposeAChallengeOrContactStripeAgain() {
    jdbc.update(
        "update commerce_payment set status='FAILED',provider_reference='pi_old' where id=?",
        premium);
    when(processor.nextActionSecret(premium, "pi_old")).thenReturn(Optional.of("pi_old_secret"));
    assertThat(controller.nextAction(customer, premium)).isEmpty();
    assertThat(controller.verify(customer, premium)).containsEntry("status", "FAILED");
    verify(processor, never()).nextActionSecret(any(), any());
    verify(processor, never()).lookup(any(), any());
  }

  @Test
  void verifyRejectsClientSuppliedOutcomeOrReference() {
    assertThatThrownBy(() -> controller.verify(customer, premium, Map.of("status", "CAPTURED")))
        .isInstanceOfSatisfying(CommerceError.class, e -> assertThat(e.status()).isEqualTo(400));
    verify(processor, never()).lookup(any(), any());
  }

  @Test
  void approvedCardWaitsForTheSignedWebhookEvenAfterAStaleDecline() throws Exception {
    when(processor.capture(premium, "ctoken_ok", "USD", 10000, 1))
        .thenReturn(result("SUCCESS", "pi_ok"));

    var reply = controller.payPremium(customer, premium, Map.of("paymentMethodToken", "ctoken_ok"));

    assertThat(reply).containsEntry("status", "REQUIRES_ACTION");
    when(processor.lookup(premium, "pi_ok")).thenReturn(Optional.of(result("DECLINED", "pi_ok")));
    assertThat(controller.verify(customer, premium)).containsEntry("status", "REQUIRES_ACTION");
    assertThat(
            jdbc.queryForObject(
                "select captured_at is null and valid_until is null from commerce_payment where id=?",
                Boolean.class,
                premium))
        .isTrue();
    assertThat(payments.read(customer, premium)).containsEntry("cardAttemptPending", true);
    verifyNoInteractions(outbox);

    var webhook =
        new StripeWebhookController(
            "whsec_test", payments, processor, jdbc, Clock.fixed(now, ZoneOffset.UTC));
    var event =
        """
        {"id":"evt_card","type":"payment_intent.succeeded","livemode":false,
         "data":{"object":{"status":"succeeded","id":"pi_ok","metadata":{"attemptId":"%s"},
          "amount_received":10000,"currency":"usd"}}}
        """
            .formatted(premium);
    var signature =
        Webhook.Signature.generateSignatureHeader(event, "whsec_test", now.getEpochSecond());
    when(processor.lookup(premium, "pi_ok")).thenReturn(Optional.of(result("SUCCESS", "pi_ok")));
    webhook.receive(event.getBytes(StandardCharsets.UTF_8), signature);
    assertThat(status()).isEqualTo("CAPTURED");
    webhook.receive(event.getBytes(StandardCharsets.UTF_8), signature);
    assertThat(status()).isEqualTo("CAPTURED");
    assertThat(payments.read(customer, premium)).containsEntry("cardAttemptPending", false);
    verify(outbox).enqueue(eq("MEMBERSHIP_ACTIVATED"), eq(customer), any(), any());
  }

  @Test
  void declinedCardFailsThePremiumOrder() {
    when(processor.capture(premium, "ctoken_no", "USD", 10000, 1))
        .thenReturn(result("DECLINED", "pi_no"));

    assertThat(controller.payPremium(customer, premium, Map.of("paymentMethodToken", "ctoken_no")))
        .containsEntry("status", "FAILED");
    verifyNoInteractions(outbox);
  }

  @Test
  void bankChallengeLeavesPremiumWaitingWithItsReference() {
    when(processor.capture(premium, "ctoken_3ds", "USD", 10000, 1))
        .thenReturn(result("PENDING", "pi_3ds"));

    assertThat(controller.payPremium(customer, premium, Map.of("paymentMethodToken", "ctoken_3ds")))
        .containsEntry("status", "REQUIRES_ACTION");
    assertThat(
            jdbc.queryForObject(
                "select provider_reference from commerce_payment where id=?",
                String.class,
                premium))
        .isEqualTo("pi_3ds");
  }

  @Test
  void alreadySettledPremiumIsNotChargedAgain() {
    jdbc.update("update commerce_payment set status='CAPTURED' where id=?", premium);

    assertThat(controller.payPremium(customer, premium, Map.of("paymentMethodToken", "ctoken_ok")))
        .containsEntry("status", "CAPTURED");
    verify(processor, never()).capture(any(), any(), any(), anyLong(), anyInt());
  }

  @Test
  void anotherCustomersPaymentIsNotFoundAndNotCharged() {
    assertThatThrownBy(
            () ->
                controller.payPremium(
                    Ids.next(), premium, Map.of("paymentMethodToken", "ctoken_ok")))
        .isInstanceOfSatisfying(CommerceError.class, e -> assertThat(e.status()).isEqualTo(404));
    verify(processor, never()).capture(any(), any(), any(), anyLong(), anyInt());
  }

  @Test
  void onlyCardFormTokensAreAccepted() {
    for (var body :
        new Map<?, ?>[] {
          Map.of(),
          Map.of("paymentMethodToken", "demo_success"),
          Map.of("paymentMethodToken", "ctoken_ok", "amount", 1),
          Map.of("paymentMethodToken", 42)
        }) {
      assertThatThrownBy(() -> controller.payPremium(customer, premium, cast(body)))
          .isInstanceOfSatisfying(CommerceError.class, e -> assertThat(e.status()).isEqualTo(400));
    }
    verify(processor, never()).capture(any(), any(), any(), anyLong(), anyInt());
  }

  @Test
  void cardTokensAreRefusedWhenPaymentsAreSimulated() {
    when(processor.acceptsCardTokens()).thenReturn(false);

    assertThatThrownBy(
            () ->
                controller.payPremium(customer, premium, Map.of("paymentMethodToken", "ctoken_ok")))
        .isInstanceOfSatisfying(CommerceError.class, e -> assertThat(e.status()).isEqualTo(409));
  }

  @Test
  void unreachableStripeKeepsTheOrderWaitingAndSaysSo() {
    when(processor.capture(any(), any(), any(), anyLong(), anyInt()))
        .thenThrow(new IllegalStateException("Stripe capture unresolved"));

    assertThatThrownBy(
            () ->
                controller.payPremium(customer, premium, Map.of("paymentMethodToken", "ctoken_ok")))
        .isInstanceOfSatisfying(CommerceError.class, e -> assertThat(e.status()).isEqualTo(503));
    assertThat(status()).isEqualTo("REQUIRES_ACTION");
  }

  @Test
  void retryAfterAnUncertainChargeLooksUpTheSameAttempt() {
    when(processor.capture(any(), any(), any(), anyLong(), anyInt()))
        .thenThrow(new IllegalStateException("reply lost"));
    assertThatThrownBy(
            () ->
                controller.payPremium(
                    customer, premium, Map.of("paymentMethodToken", "ctoken_first")))
        .isInstanceOf(CommerceError.class);
    when(processor.lookup(premium, null))
        .thenReturn(Optional.of(result("SUCCESS", "pi_recovered")));
    assertThat(
            controller.payPremium(customer, premium, Map.of("paymentMethodToken", "ctoken_second")))
        .containsEntry("status", "REQUIRES_ACTION");
    assertThat(payments.read(customer, premium)).containsEntry("cardAttemptPending", true);
    verify(processor, times(1)).capture(any(), any(), any(), anyLong(), anyInt());
  }

  @Test
  void bankChallengeSecretGoesOnlyToTheOwner() {
    jdbc.update("update commerce_payment set provider_reference='pi_3ds' where id=?", premium);
    when(processor.nextActionSecret(premium, "pi_3ds")).thenReturn(Optional.of("pi_3ds_secret"));

    assertThat(controller.nextAction(customer, premium))
        .containsEntry("clientSecret", "pi_3ds_secret");
    assertThatThrownBy(() -> controller.nextAction(Ids.next(), premium))
        .isInstanceOf(CommerceError.class);
  }

  @Test
  void noBankChallengeWithoutAStripeReference() {
    assertThat(controller.nextAction(customer, premium)).doesNotContainKey("clientSecret");
    verify(processor, never()).nextActionSecret(any(), any());
  }

  @Test
  void verifyAfterTheBankChallengeWaitsForSignedConfirmation() {
    jdbc.update("update commerce_payment set provider_reference='pi_3ds' where id=?", premium);
    when(processor.lookup(premium, "pi_3ds")).thenReturn(Optional.of(result("SUCCESS", "pi_3ds")));

    assertThat(controller.verify(customer, premium)).containsEntry("status", "REQUIRES_ACTION");
    assertThat(payments.read(customer, premium)).containsEntry("cardAttemptPending", true);
    verifyNoInteractions(outbox);
  }

  @Test
  void verifyWithoutAStripeReferenceIsAConflict() {
    assertThatThrownBy(() -> controller.verify(customer, premium))
        .isInstanceOfSatisfying(CommerceError.class, e -> assertThat(e.status()).isEqualTo(409));
  }

  @Test
  void verifyWhileStripeIsUnreachableKeepsTheOrderWaiting() {
    jdbc.update("update commerce_payment set provider_reference='pi_3ds' where id=?", premium);
    when(processor.lookup(premium, "pi_3ds")).thenThrow(new IllegalStateException("down"));

    assertThatThrownBy(() -> controller.verify(customer, premium))
        .isInstanceOfSatisfying(CommerceError.class, e -> assertThat(e.status()).isEqualTo(503));
    assertThat(status()).isEqualTo("REQUIRES_ACTION");
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> cast(Map<?, ?> body) {
    return (Map<String, Object>) body;
  }
}
