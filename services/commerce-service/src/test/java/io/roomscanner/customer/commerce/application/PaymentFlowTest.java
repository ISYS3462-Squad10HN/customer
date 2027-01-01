package io.roomscanner.customer.commerce.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.roomscanner.customer.commerce.CommerceDatabaseTest;
import io.roomscanner.customer.commerce.CommerceError;
import io.roomscanner.customer.commerce.Ids;
import io.roomscanner.customer.commerce.adapters.in.CardPaymentController;
import io.roomscanner.customer.commerce.adapters.in.DemoPaymentController;
import io.roomscanner.customer.commerce.adapters.in.MembershipController;
import io.roomscanner.customer.commerce.adapters.in.PaymentController;
import io.roomscanner.customer.commerce.adapters.in.StripeWebhookController;
import io.roomscanner.customer.commerce.adapters.out.CommerceRepository;
import java.sql.Timestamp;
import java.time.*;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;

class PaymentFlowTest extends CommerceDatabaseTest {
  final UUID customer = Ids.next();
  final UUID booking = Ids.next();
  final UUID payment = Ids.next();
  final UUID reservation = Ids.next();
  final Instant now = Instant.parse("2026-12-16T00:00:00Z");
  final Clock clock = Clock.fixed(now, ZoneOffset.UTC);
  final DemoPaymentProcessor port = mock(DemoPaymentProcessor.class);
  final CommerceOutbox outbox = mock(CommerceOutbox.class);
  final CommerceRepository repository = new CommerceRepository(jdbc);
  final String key = "local-idempotency-key";
  BookingPaymentService payments;
  SettlementService settlement;
  BookingOutcomeService outcomes;

  PaymentPort.Result success(String reference) {
    return captured(reference, now.minusSeconds(1));
  }

  PaymentPort.Result captured(String reference, Instant when) {
    return new PaymentPort.Result("SUCCESS", reference, "platform", "USD", 11475, when);
  }

  @BeforeEach
  void fixture() {
    when(port.account()).thenReturn("platform");
    payments = new BookingPaymentService(jdbc, tx, port, outbox, clock);
    settlement = new SettlementService(jdbc, tx, port, outbox, clock);
    outcomes = new BookingOutcomeService(jdbc, tx, settlement, outbox);
    UUID room = Ids.next(), provider = Ids.next(), intent = Ids.next(), quote = Ids.next();
    jdbc.update(
        "insert into commerce_intent(id,customer_id,current_handle) values(?,?,?)",
        intent,
        customer,
        quote);
    jdbc.update(
        """
        insert into commerce_quote(id,intent_id,customer_id,provider_id,room_id,city_code,check_in,check_out,room_quantity,adults,children,
          owner_quote_id,room_name,premium,repriced,currency,amount_minor,discount_amount_minor,expires_at)
        values(?,?,?,?,?,'JP-TYO','2027-01-15','2027-01-18',1,2,0,'owner-1','room',false,false,'USD',11475,0,?)
        """,
        quote,
        intent,
        customer,
        provider,
        room,
        Timestamp.from(now.plusSeconds(60)));
    jdbc.update(
        """
        insert into commerce_booking(id,customer_id,payment_id,quote_id,provider_id,room_id,city_code,check_in,check_out,
           room_quantity,adults,children,room_name,currency,amount_minor,discount_amount_minor,status)
        values(?,?,?,?,?,?,'JP-TYO','2027-01-15','2027-01-18',1,2,0,'room','USD',11475,0,'RECONCILING_PAYMENT')
        """,
        booking,
        customer,
        payment,
        quote,
        provider,
        room);
    jdbc.update(
        """
        insert into commerce_payment(id,customer_id,booking_id,purpose,status,currency,amount_minor)
        values(?,?,?,'BOOKING','PROCESSING','USD',11475)
        """,
        payment,
        customer,
        booking);
  }

  @Test
  void refusedTokenFailsTheBookingWithoutResubmission() {
    when(port.capture(payment, "ctoken_old", "USD", 11475))
        .thenThrow(new PaymentPort.NotCharged("token expired"));
    assertThatThrownBy(() -> payments.capture(payment, "ctoken_old"))
        .isInstanceOfSatisfying(
            CommerceError.class,
            e -> {
              assertThat(e.status()).isEqualTo(402);
              assertThat(e.reason()).isNull();
              assertThat(e.getMessage()).isEqualTo(DeclineReason.OTHER.message());
            });
    assertThat(payments.read(customer, payment)).containsEntry("status", "FAILED");
    assertThat(repository.find(customer, booking).status()).isEqualTo("REJECTED");
    payments.capture(payment, "ctoken_fresh");
    verify(port, times(1)).capture(any(), any(), any(), anyLong());
    verifyNoInteractions(outbox);
  }

  private DemoPaymentController demoPayments() {
    var webhook = new StripeWebhookController("whsec_test", payments, port, jdbc, clock);
    return new DemoPaymentController("whsec_test", webhook, null, payments, port, jdbc, clock);
  }

  @Test
  void expiredQuoteOnlyAllowsRecoveryOfAnExistingCapture() throws Exception {
    var demo = demoPayments();
    var card =
        new CardPaymentController(
            port,
            payments,
            jdbc,
            "pk_test_public",
            new PremiumCheckoutDestination("https://portal.example", false));
    jdbc.update("update commerce_quote set expires_at=?", Timestamp.from(now));
    jdbc.update("update commerce_payment set provider_reference='pi'");
    assertThatThrownBy(() -> demo.complete(customer, payment, Map.of("purpose", "BOOKING")))
        .isInstanceOfSatisfying(
            CommerceError.class, e -> assertThat(e.code()).isEqualTo("QUOTE_EXPIRED"));
    assertThat(card.nextAction(customer, payment)).isEmpty();
    verify(port, never()).nextActionSecret(any(), any());
    when(port.lookup(payment, "pi")).thenReturn(Optional.of(success("pi")));
    demo.complete(customer, payment, Map.of("purpose", "BOOKING"));
    verify(port, never()).complete(any(), any(), any(), anyLong(), anyBoolean());
    verify(outbox).enqueue(eq("BOOKING_CREATE"), eq(booking), anyString(), anyString());
  }

  @Test
  void bookingCardCannotBeReplacedWithSimulatedPayment() {
    when(port.capture(payment, "ctoken_card", "USD", 11475))
        .thenReturn(new PaymentPort.Result("PENDING", "pi", "platform", "USD", 11475));
    payments.capture(payment, "ctoken_card");
    var demo = demoPayments();
    assertThatThrownBy(() -> demo.complete(customer, payment, Map.of("purpose", "BOOKING")))
        .isInstanceOfSatisfying(CommerceError.class, e -> assertThat(e.status()).isEqualTo(409));
    verify(port, never()).complete(any(), any(), any(), anyLong(), anyBoolean());
    verifyNoInteractions(outbox);
  }

  @Test
  void lostResponseAndDuplicateEventsDispatchOnce() {
    when(port.capture(payment, "test", "USD", 11475))
        .thenThrow(new IllegalStateException("lost response"));
    payments.capture(payment, "test");
    payments.capture(payment, "test");
    verify(port).capture(payment, "test", "USD", 11475);
    verifyNoInteractions(outbox);
    for (var mismatch :
        new PaymentPort.Result[] {
          new PaymentPort.Result("SUCCESS", "pi", "platform", "KRW", 11475),
          new PaymentPort.Result("SUCCESS", "pi", "platform", "USD", 11474),
          new PaymentPort.Result("SUCCESS", "pi", "other", "USD", 11475)
        }) {
      assertThatThrownBy(() -> payments.confirm(payment, mismatch))
          .isInstanceOf(CommerceError.class);
    }
    verifyNoInteractions(outbox);
    payments.confirm(payment, success("pi"));
    payments.confirm(payment, success("pi"));
    verify(outbox).enqueue(eq("BOOKING_CREATE"), eq(booking), anyString(), contains("owner-1"));
    assertThatThrownBy(() -> payments.confirm(payment, success("other")))
        .isInstanceOf(CommerceError.class);
    assertThatThrownBy(() -> payments.read(Ids.next(), payment)).isInstanceOf(CommerceError.class);
    assertThat(payments.read(customer, payment)).containsEntry("status", "CAPTURED");
  }

  private BookingPaymentService at(Instant time) {
    return new BookingPaymentService(jdbc, tx, port, outbox, Clock.fixed(time, ZoneOffset.UTC));
  }

  @Test
  void aLateUnknownReplyCannotInvalidateAnAlreadyRecoveredCapture() {
    when(port.lookup(payment, null)).thenReturn(Optional.of(success("pi_recovered")));
    when(port.capture(payment, "test", "USD", 11475))
        .thenAnswer(
            ignored -> {
              at(now.plusSeconds(60)).reconcileStale();
              return new PaymentPort.Result("PENDING", null, "platform", "USD", 11475);
            });
    payments.capture(payment, "test");
    assertThat(payments.read(customer, payment)).containsEntry("status", "CAPTURED");
    verify(outbox)
        .enqueue(eq("BOOKING_CREATE"), eq(booking), anyString(), contains("pi_recovered"));
    verifyNoMoreInteractions(outbox);
  }

  @Test
  void lostCaptureReplyIsRecoveredByLookupAt1505WithoutResubmission() {
    var expiry = Instant.parse("2026-12-16T15:00:00Z");
    jdbc.update("update commerce_quote set expires_at=?", Timestamp.from(expiry));
    when(port.capture(payment, "test", "USD", 11475)).thenThrow(new IllegalStateException());
    at(expiry.minusSeconds(2)).capture(payment, "test");
    when(port.lookup(payment, null))
        .thenReturn(Optional.of(captured("pi", expiry.minusSeconds(1))));
    at(expiry.plusSeconds(57)).reconcileStale();
    verify(port, never()).lookup(any(), any());
    at(expiry.plusSeconds(300)).reconcileStale();
    at(expiry.plusSeconds(400)).reconcileStale();
    verify(port).lookup(payment, null);
    verify(port).capture(payment, "test", "USD", 11475);
    var payload = org.mockito.ArgumentCaptor.forClass(String.class);
    verify(outbox).enqueue(eq("BOOKING_CREATE"), eq(booking), anyString(), payload.capture());
    var proof =
        new tools.jackson.databind.json.JsonMapper().readTree(payload.getValue()).path("payment");
    assertThat(Instant.parse(proof.path("capturedAt").asString()))
        .isEqualTo(expiry.minusSeconds(1));
    verifyNoMoreInteractions(outbox);
  }

  @Test
  void emptySearchPastRetryWindowStaysUnknownThenUsesKnownReference() {
    when(port.capture(payment, "test", "USD", 11475)).thenThrow(new IllegalStateException());
    payments.capture(payment, "test");
    when(port.lookup(payment, null))
        .thenReturn(Optional.empty())
        .thenThrow(new IllegalStateException());
    at(now.plus(Duration.ofHours(25))).reconcileStale();
    at(now.plus(Duration.ofHours(26))).reconcileStale();
    verify(port, times(2)).lookup(payment, null);
    assertThat(payments.read(customer, payment)).containsEntry("status", "PROCESSING");
    verifyNoInteractions(outbox);
    payments.confirm(payment, new PaymentPort.Result("PENDING", "pi", "platform", "USD", 11475));
    when(port.lookup(payment, "pi")).thenReturn(Optional.of(success("pi")));
    at(now.plus(Duration.ofHours(27))).reconcileStale();
    verify(port).lookup(payment, "pi");
    verify(port).capture(payment, "test", "USD", 11475);
    verify(port, never()).settle(any(), any(), any(), any(), anyLong());
    verify(outbox).enqueue(eq("BOOKING_CREATE"), eq(booking), anyString(), anyString());
  }

  @Test
  void anOlderRetryIsNotStarvedByFiftyNewAttempts() {
    jdbc.update("update commerce_payment set capture_started_at=?", Timestamp.from(now));
    at(now.plusSeconds(60)).reconcileStale();
    for (int i = 0; i < 50; i++) {
      var other = Ids.next();
      var attempt = Ids.next();
      jdbc.update(
          """
          insert into commerce_booking(id,customer_id,payment_id,quote_id,provider_id,room_id,city_code,check_in,check_out,
          room_quantity,adults,children,room_name,currency,amount_minor,discount_amount_minor,status)
          select ?,customer_id,?,quote_id,provider_id,room_id,city_code,check_in,check_out,
          room_quantity,adults,children,room_name,currency,amount_minor,discount_amount_minor,status
          from commerce_booking where id=?
          """,
          other,
          attempt,
          booking);
      jdbc.update(
          """
          insert into commerce_payment(id,customer_id,booking_id,purpose,status,currency,amount_minor,capture_started_at)
          values(?,?,?,'BOOKING','PROCESSING','USD',11475,?)
          """,
          attempt,
          customer,
          other,
          Timestamp.from(now.plusSeconds(61)));
    }
    at(now.plusSeconds(121)).reconcileStale();
    verify(port, times(2)).lookup(payment, null);
    verify(port, times(51)).lookup(any(), isNull());
    at(now.plusSeconds(122)).reconcileStale();
    verify(port, times(52)).lookup(any(), isNull());
    verifyNoInteractions(outbox);
  }

  @Test
  void aLateCallbackForAnOnTimeCaptureDispatchesOnceUsingProcessorTime() {
    jdbc.update("update commerce_quote set expires_at=?", Timestamp.from(now.minusSeconds(1)));
    var onTime = now.minusSeconds(2);
    payments.confirm(payment, captured("pi_before", onTime));
    payments.confirm(payment, captured("pi_before", onTime));
    assertThat(payments.read(customer, payment)).containsEntry("status", "CAPTURED");
    assertThat(
            jdbc.queryForObject(
                "select captured_at from commerce_payment where id=?", Timestamp.class, payment))
        .isEqualTo(Timestamp.from(onTime));
    verify(outbox).enqueue(eq("BOOKING_CREATE"), eq(booking), anyString(), contains("pi_before"));
    verifyNoMoreInteractions(outbox);
  }

  @Test
  void wholeSecondCaptureCannotProveItBeatAFractionalExpiryInTheSameSecond() {
    jdbc.update("update commerce_quote set expires_at=?", Timestamp.from(now.plusMillis(500)));
    at(now.plusSeconds(1)).confirm(payment, captured("pi_boundary", now));
    assertThat(payments.read(customer, payment)).containsEntry("status", "PROCESSING");
    verifyNoInteractions(outbox);
  }

  @Test
  void equalityAndLaterCaptureStayWithTheOriginalAttemptAndDoNotDispatch() {
    jdbc.update("update commerce_quote set expires_at=?", Timestamp.from(now));
    payments.confirm(payment, captured("pi_equal", now));
    payments.confirm(payment, captured("pi_equal", now.plusSeconds(1)));
    assertThat(payments.read(customer, payment))
        .containsEntry("status", "PROCESSING")
        .doesNotContainKey("capturedAt");
    assertThat(
            jdbc.queryForObject(
                "select reconciliation_capture_at from commerce_payment where id=?",
                Timestamp.class,
                payment))
        .isEqualTo(Timestamp.from(now));
    payments.capture(payment, "test");
    verify(port, never()).capture(any(), anyString(), anyString(), anyLong());
    verifyNoInteractions(outbox);
  }

  @Test
  void anImpossibleFutureCaptureTimeKeepsLookingForCorrectedEvidence() {
    var expiry = Instant.parse("2026-12-16T15:00:00Z");
    jdbc.update("update commerce_quote set expires_at=?", Timestamp.from(expiry));
    when(port.capture(payment, "test", "USD", 11475)).thenThrow(new IllegalStateException());
    at(expiry.minusSeconds(120)).capture(payment, "test");
    when(port.lookup(eq(payment), any()))
        .thenReturn(Optional.of(captured("pi", expiry.plusSeconds(60))))
        .thenReturn(Optional.of(captured("pi", expiry.minusSeconds(120))));
    at(expiry.minusSeconds(60)).reconcileStale();
    assertThat(payments.read(customer, payment)).containsEntry("status", "PROCESSING");
    verifyNoInteractions(outbox);
    at(expiry.plusSeconds(60)).reconcileStale();
    at(expiry.plusSeconds(180)).reconcileStale();
    assertThat(payments.read(customer, payment)).containsEntry("status", "CAPTURED");
    verify(port).capture(payment, "test", "USD", 11475);
    verify(port, never()).settle(any(), any(), any(), any(), anyLong());
    verify(outbox).enqueue(eq("BOOKING_CREATE"), eq(booking), anyString(), contains("\"pi\""));
    verifyNoMoreInteractions(outbox);
  }

  @Test
  void aFutureCaptureTimeLaterConfirmedAsLateNeverDispatches() {
    jdbc.update("update commerce_quote set expires_at=?", Timestamp.from(now.plusSeconds(30)));
    payments.confirm(payment, captured("pi", now.plusSeconds(60)));
    at(now.plusSeconds(120)).confirm(payment, captured("pi", now.plusSeconds(60)));
    assertThatThrownBy(
            () -> at(now.plusSeconds(120)).confirm(payment, captured("pi", now.plusSeconds(10))))
        .isInstanceOf(CommerceError.class);
    assertThat(payments.read(customer, payment)).containsEntry("status", "PROCESSING");
    verifyNoInteractions(outbox);
  }

  @Test
  void missingCaptureTimeWaitsForEvidenceWithoutDispatching() {
    payments.confirm(payment, captured("pi_unknown", null));
    payments.confirm(
        payment, new PaymentPort.Result("PENDING", "pi_unknown", "platform", "USD", 11475));
    payments.confirm(
        payment, new PaymentPort.Result("FAILED", "pi_unknown", "platform", "USD", 11475));
    payments.capture(payment, "test");
    verify(port, never()).capture(any(), anyString(), anyString(), anyLong());
    assertThat(payments.read(customer, payment)).containsEntry("status", "PROCESSING");
    verifyNoInteractions(outbox);
    payments.confirm(payment, captured("pi_unknown", now));
    verify(outbox).enqueue(eq("BOOKING_CREATE"), eq(booking), anyString(), contains("pi_unknown"));
  }

  @Test
  void approvalThenCancellationKeepsRefundAndRecoverySeparate() {
    UUID release = Ids.next(), refund = Ids.next();
    payments.confirm(payment, success("pi"));
    outcomes.apply(booking, 1, "PENDING_APPROVAL", reservation, null);
    when(port.settle(release, "RELEASE", "pi", "USD", 11475)).thenReturn(success("tr"));
    outcomes.apply(booking, 2, "CONFIRMED", reservation, release);
    outcomes.apply(booking, 2, "CONFIRMED", reservation, release);
    verify(port).settle(release, "RELEASE", "pi", "USD", 11475);
    verify(outbox).enqueue(eq("BOOKING_CONFIRMED"), eq(booking), anyString(), anyString());
    when(port.settle(refund, "REFUND", "pi", "USD", 11475)).thenReturn(success("re"));
    when(port.settle(refund, "REVERSAL", "tr", "USD", 11475))
        .thenReturn(new PaymentPort.Result("FAILED", null, "platform", "USD", 11475));
    outcomes.apply(booking, 3, "CANCELLED_BY_PROVIDER", reservation, refund);
    outcomes.apply(booking, 4, "CANCELLED_BY_PROVIDER", reservation, refund);
    assertThat(payments.read(customer, payment))
        .containsEntry("status", "REFUNDED")
        .containsEntry("refundedAmountMinor", 11475L);
    verify(port).settle(refund, "REFUND", "pi", "USD", 11475);
    verify(port).settle(refund, "REVERSAL", "tr", "USD", 11475);
    verify(outbox)
        .enqueue(
            "REFUND_COMPLETED", booking, booking.toString(), "{\"bookingId\":\"" + booking + "\"}");
    verify(outbox, atLeastOnce())
        .enqueue(eq("PAYMENT_SETTLEMENT"), eq(booking), anyString(), contains("FAILED"));
  }

  @Test
  void refundChecksAreBoundedAndEveryPendingRefundGetsItsTurn() {
    var actions = new java.util.ArrayList<UUID>();
    for (int i = 0; i < 60; i++) {
      UUID premium = Ids.next(), action = Ids.next();
      jdbc.update(
          """
          insert into commerce_payment(id,customer_id,purpose,status,currency,amount_minor,processor_account)
          values(?,?,'PREMIUM','REFUND_PENDING','USD',10000,'platform')
          """,
          premium,
          customer);
      jdbc.update(
          """
          insert into commerce_settlement(action_id,operation,payment_id,original_reference,status)
          values(?,'REFUND',?,?,'PENDING')
          """,
          action,
          premium,
          "pi_" + i);
      actions.add(action);
    }

    settlement.reconcilePending();
    verify(port, times(50)).lookupRefund(any(), any());

    settlement.reconcilePending();
    for (int i = 0; i < actions.size(); i++)
      verify(port, atLeastOnce()).lookupRefund(actions.get(i), "pi_" + i);
  }

  @Test
  void paidRejectionWithoutAnOwnerIdRequiresADefinitiveOutcome() {
    payments.confirm(payment, success("pi"));
    outcomes.apply(booking, 1, "OUTCOME_UNKNOWN", null, null);
    outcomes.apply(booking, 1, "BOOKING_NOT_FOUND", null, null);
    assertThat(payments.read(customer, payment)).containsEntry("status", "CAPTURED");
    UUID refund = Ids.next();
    when(port.settle(refund, "REFUND", "pi", "USD", 11475))
        .thenThrow(new IllegalStateException("response lost"));
    outcomes.apply(booking, 2, "REJECTED", null, refund);
    assertThat(payments.read(customer, payment)).containsEntry("status", "REFUND_PENDING");
    outcomes.apply(booking, 3, "REJECTED", null, refund);
    settlement.resume();
    when(port.lookupRefund(refund, "pi"))
        .thenThrow(new IllegalStateException("unavailable"))
        .thenReturn(Optional.empty())
        .thenReturn(Optional.of(success("re")));
    settlement.reconcilePending();
    settlement.reconcilePending();
    assertThat(payments.read(customer, payment)).containsEntry("status", "REFUND_PENDING");
    settlement.reconcilePending();
    assertThat(payments.read(customer, payment)).containsEntry("status", "REFUNDED");
    settlement.reconcilePending();
    verify(port, times(3)).lookupRefund(refund, "pi");
    verify(port).settle(refund, "REFUND", "pi", "USD", 11475);
    settlement.resolve(refund, "REFUND", success("re"));
    settlement.resolve(refund, "REFUND", success("re"));
    assertThat(payments.read(customer, payment)).containsEntry("status", "REFUNDED");
  }

  @Test
  void rejectedPendingReservationMustMatchTheOriginalOwnerId() {
    payments.confirm(payment, success("pi"));
    outcomes.apply(booking, 1, "PENDING_APPROVAL", reservation, null);
    UUID refund = Ids.next();
    assertThatThrownBy(() -> outcomes.apply(booking, 2, "REJECTED", Ids.next(), refund))
        .isInstanceOf(CommerceError.class);
    when(port.settle(refund, "REFUND", "pi", "USD", 11475)).thenReturn(success("re"));
    outcomes.apply(booking, 2, "REJECTED", reservation, refund);
    assertThat(payments.read(customer, payment)).containsEntry("status", "REFUNDED");
    verify(port).settle(refund, "REFUND", "pi", "USD", 11475);
  }

  private PaymentController controller() {
    return new PaymentController(
        payments, new BookingCancellationService(jdbc, tx, repository, outbox));
  }

  @Test
  void approvalDuringCancellationCannotReleaseBeforeTheDecision() {
    payments.confirm(payment, success("pi"));
    var api = controller();
    var reason = Map.<String, Object>of("reason", "Plans changed");
    assertThatThrownBy(() -> api.cancel(Ids.next(), booking, key, reason))
        .isInstanceOf(CommerceError.class);
    assertThat(api.cancel(customer, booking, key, reason))
        .containsEntry("status", "CANCELLATION_REQUESTED");
    api.cancel(customer, booking, key, reason);
    verify(outbox)
        .enqueue(eq("BOOKING_CANCEL"), eq(booking), anyString(), contains("Plans changed"));
    assertThatThrownBy(() -> api.cancel(customer, booking, key, Map.of()))
        .isInstanceOf(CommerceError.class);
    UUID release = Ids.next(), refund = Ids.next();
    outcomes.apply(booking, 1, "CONFIRMED", reservation, release);
    settlement.resume();
    when(port.settle(refund, "REFUND", "pi", "USD", 11475)).thenReturn(success("re"));
    outcomes.apply(booking, 2, "CANCELLED_BY_CUSTOMER", reservation, refund);
    settlement.resume();
    verify(port, never()).settle(eq(release), anyString(), anyString(), anyString(), anyLong());
    assertThat(api.payment(customer, payment)).containsEntry("status", "REFUNDED");
    assertThatThrownBy(() -> api.cancel(customer, booking, key + "2", Map.of()))
        .isInstanceOf(CommerceError.class);
    assertThatThrownBy(() -> api.cancel(customer, booking, key, Map.of("reason", "a".repeat(501))))
        .isInstanceOf(CommerceError.class);
    assertThatThrownBy(() -> api.cancel(customer, booking, key, Map.of("invalid", "field")))
        .isInstanceOf(CommerceError.class);
  }

  @Test
  void refusedCancellationRestoresTheApprovedReservationAndRejectsLateRejection() {
    payments.confirm(payment, success("pi"));
    outcomes.apply(booking, 1, "PENDING_APPROVAL", reservation, null);
    controller().cancel(customer, booking, key, Map.of());
    UUID release = Ids.next();
    outcomes.apply(booking, 2, "CONFIRMED", reservation, release);
    when(port.settle(release, "RELEASE", "pi", "USD", 11475)).thenReturn(success("tr"));
    outcomes.apply(booking, 3, "CANCEL_REFUSED", reservation, null);
    verify(port).settle(release, "RELEASE", "pi", "USD", 11475);
    assertThatThrownBy(() -> outcomes.apply(booking, 4, "REJECTED", reservation, Ids.next()))
        .isInstanceOf(CommerceError.class);
    assertThat(payments.read(customer, payment)).containsEntry("status", "RELEASED");
  }

  @Test
  void anOlderRevisionArrivingLateCannotUndoTheOwnersNewerDecision() {
    UUID release = Ids.next();
    payments.confirm(payment, success("pi"));
    when(port.settle(release, "RELEASE", "pi", "USD", 11475)).thenReturn(success("tr"));
    outcomes.apply(booking, 2, "CONFIRMED", reservation, release);
    // #93: out-of-order delivery of revision 1 is ignored, whatever it says.
    outcomes.apply(booking, 1, "PENDING_APPROVAL", reservation, null);
    outcomes.apply(booking, 1, "REJECTED", reservation, Ids.next());
    assertThat(repository.find(customer, booking).status()).isEqualTo("CONFIRMED");
    assertThat(payments.read(customer, payment)).containsEntry("status", "RELEASED");
    verify(port, times(1)).settle(any(), anyString(), anyString(), anyString(), anyLong());
    verify(outbox, never()).enqueue(eq("BOOKING_CANCELLED"), any(), anyString(), anyString());
    verify(outbox, times(1))
        .enqueue(eq("BOOKING_CONFIRMED"), eq(booking), anyString(), anyString());
  }

  @Test
  void theSameApprovalDeliveredConcurrentlyReleasesAndConfirmsOnce() throws Exception {
    UUID release = Ids.next();
    payments.confirm(payment, success("pi"));
    when(port.settle(release, "RELEASE", "pi", "USD", 11475)).thenReturn(success("tr"));
    var start = new java.util.concurrent.CyclicBarrier(2);
    Runnable deliver =
        () -> {
          try {
            start.await(5, java.util.concurrent.TimeUnit.SECONDS);
          } catch (Exception e) {
            throw new IllegalStateException(e);
          }
          outcomes.apply(booking, 1, "CONFIRMED", reservation, release);
        };
    try (var pool = java.util.concurrent.Executors.newFixedThreadPool(2)) {
      var a = pool.submit(deliver);
      var b = pool.submit(deliver);
      a.get(10, java.util.concurrent.TimeUnit.SECONDS);
      b.get(10, java.util.concurrent.TimeUnit.SECONDS);
    }
    assertThat(repository.find(customer, booking).status()).isEqualTo("CONFIRMED");
    verify(port, times(1)).settle(release, "RELEASE", "pi", "USD", 11475);
    verify(outbox, times(1))
        .enqueue(eq("BOOKING_CONFIRMED"), eq(booking), anyString(), anyString());
  }

  @Test
  void aDeclineKeepsOnlyTheContractReasonAndItsCustomerWording() {
    when(port.capture(payment, "declined", "USD", 11475))
        .thenReturn(
            new PaymentPort.Result(
                "DECLINED",
                "pi",
                "platform",
                "USD",
                11475,
                null,
                DeclineReason.INSUFFICIENT_FUNDS));
    assertThatThrownBy(() -> payments.capture(payment, "declined"))
        .isInstanceOfSatisfying(
            CommerceError.class,
            e -> {
              assertThat(e.code()).isEqualTo("PAYMENT_DECLINED");
              assertThat(e.reason()).isEqualTo(DeclineReason.INSUFFICIENT_FUNDS);
              assertThat(e.getMessage())
                  .isEqualTo(
                      "Your account has insufficient funds. Use a different payment method.");
            });
    assertThat(
            jdbc.queryForObject(
                "select decline_reason from commerce_payment where id=?", String.class, payment))
        .isEqualTo("INSUFFICIENT_FUNDS");
  }

  @Test
  void declineUsesTheReasonAlreadyCommittedByReconciliation() {
    when(port.capture(payment, "slow", "USD", 11475))
        .thenAnswer(
            invocation -> {
              payments.confirm(
                  payment,
                  new PaymentPort.Result(
                      "DECLINED",
                      "pi",
                      "platform",
                      "USD",
                      11475,
                      null,
                      DeclineReason.CARD_EXPIRED));
              return new PaymentPort.Result("DECLINED", "pi", "platform", "USD", 11475);
            });
    assertThatThrownBy(() -> payments.capture(payment, "slow"))
        .isInstanceOfSatisfying(
            CommerceError.class, e -> assertThat(e.reason()).isEqualTo(DeclineReason.CARD_EXPIRED));
    verifyNoInteractions(outbox);
  }

  @Test
  void aDeclineWithoutAReliableReasonUsesTheGeneralWording() {
    when(port.capture(payment, "declined", "USD", 11475))
        .thenReturn(new PaymentPort.Result("DECLINED", "pi", "platform", "USD", 11475));
    assertThatThrownBy(() -> payments.capture(payment, "declined"))
        .isInstanceOfSatisfying(
            CommerceError.class,
            e -> {
              assertThat(e.reason()).isNull();
              assertThat(e.getMessage())
                  .isEqualTo(
                      "Your payment was declined. Check your payment details or use a different method.");
            });
  }

  @Test
  void declineIsDefinitiveAndNeverDispatches() {
    when(port.capture(payment, "declined", "USD", 11475))
        .thenReturn(new PaymentPort.Result("DECLINED", "pi", "platform", "USD", 11475));
    assertThatThrownBy(() -> payments.capture(payment, "declined"))
        .isInstanceOfSatisfying(
            CommerceError.class, error -> assertThat(error.status()).isEqualTo(402));
    assertThat(payments.read(customer, payment)).containsEntry("status", "FAILED");
    verifyNoInteractions(outbox);
  }

  @Test
  void lateReleaseAfterRefundTriggersOnlyProviderRecovery() {
    UUID release = Ids.next(), refund = Ids.next();
    payments.confirm(payment, success("pi"));
    when(port.settle(release, "RELEASE", "pi", "USD", 11475))
        .thenThrow(new IllegalStateException("timeout"));
    outcomes.apply(booking, 1, "CONFIRMED", reservation, release);
    when(port.settle(refund, "REFUND", "pi", "USD", 11475)).thenReturn(success("re"));
    outcomes.apply(booking, 2, "CANCELLED_BY_PROVIDER", reservation, refund);
    assertThat(payments.read(customer, payment)).containsEntry("status", "REFUNDED");
    when(port.settle(refund, "REVERSAL", "tr", "USD", 11475)).thenReturn(success("rev"));
    settlement.resolve(release, "RELEASE", success("tr"));
    settlement.resolve(release, "RELEASE", success("tr"));
    verify(port).settle(refund, "REVERSAL", "tr", "USD", 11475);
    verify(port).settle(refund, "REFUND", "pi", "USD", 11475);
    assertThat(payments.read(customer, payment)).containsEntry("status", "REFUNDED");
  }

  @Test
  void uncertainPaymentCannotCancelOrAdvanceBeforeVerification() {
    payments.confirm(payment, new PaymentPort.Result("PENDING", "pi", "platform", "USD", 11475));
    assertThatThrownBy(() -> controller().cancel(customer, booking, key, Map.of()))
        .isInstanceOf(CommerceError.class);
    assertThatThrownBy(() -> outcomes.apply(booking, 1, "CONFIRMED", reservation, Ids.next()))
        .isInstanceOf(CommerceError.class);
    assertThatThrownBy(() -> payments.confirm(Ids.next(), success("pi")))
        .isInstanceOf(CommerceError.class);
    assertThatThrownBy(() -> payments.confirm(payment, success("different")))
        .isInstanceOf(CommerceError.class);
    assertThat(payments.read(customer, payment)).containsEntry("status", "PROCESSING");
    verifyNoInteractions(outbox);
  }

  @Test
  void failedRefundIsDistinctFromUnknownAndCannotBeReplayedByAnotherDecision() {
    UUID refund = Ids.next();
    payments.confirm(payment, success("pi"));
    when(port.settle(refund, "REFUND", "pi", "USD", 11475))
        .thenReturn(new PaymentPort.Result("FAILED", null, "platform", "USD", 11475));
    outcomes.apply(booking, 1, "REJECTED", null, refund);
    outcomes.apply(booking, 2, "REJECTED", null, Ids.next());
    settlement.resume();
    assertThat(payments.read(customer, payment))
        .containsEntry("status", "REFUND_FAILED")
        .containsEntry("refundedAmountMinor", 0L);
    verify(port).settle(any(), eq("REFUND"), eq("pi"), eq("USD"), eq(11475L));
    verify(outbox, never()).enqueue(eq("REFUND_COMPLETED"), any(), anyString(), anyString());
  }

  @Test
  void premiumCheckoutReplayReturnsTheOriginalPaymentWhileNewCheckoutIsPaused() {
    when(port.acceptsCardTokens()).thenReturn(true);
    var service =
        new PremiumMembershipService(
            jdbc,
            tx,
            repository,
            outbox,
            clock,
            new PremiumCheckoutDestination("https://portal.example", false),
            payments,
            "pk_test_fixture");
    var api = new MembershipController(service);
    var body = Map.<String, Object>of("returnPath", "/account/premium");
    var checkout = api.checkout(customer, key, body);
    org.springframework.test.util.ReflectionTestUtils.setField(service, "checkoutEnabled", false);
    assertThat(api.checkout(customer, key, body)).isEqualTo(checkout);
    assertThat(payments.read(customer, checkout.paymentId()))
        .containsEntry("status", "REQUIRES_ACTION");
    assertThatThrownBy(() -> api.checkout(customer, key, Map.of("returnPath", "/account")))
        .isInstanceOfSatisfying(CommerceError.class, e -> assertThat(e.status()).isEqualTo(409));
    assertThatThrownBy(() -> api.checkout(Ids.next(), key, body))
        .isInstanceOfSatisfying(CommerceError.class, e -> assertThat(e.status()).isEqualTo(503));
    assertThatThrownBy(() -> api.checkout(customer, key + "missing", body))
        .isInstanceOfSatisfying(CommerceError.class, e -> assertThat(e.status()).isEqualTo(503));
    assertThat(
            jdbc.queryForObject(
                "select count(*) from commerce_payment where purpose='PREMIUM'", Integer.class))
        .isEqualTo(1);
    assertThat(
            jdbc.queryForObject(
                "select count(*) from commerce_booking_request where operation='PREMIUM'",
                Integer.class))
        .isEqualTo(1);
    verify(port, never()).capture(any(), anyString(), anyString(), anyLong());
  }

  @Test
  void annualPremiumSharesTheAdapterWithoutCreatingABookingOrRenewingOnExpiry() {
    when(port.acceptsCardTokens()).thenReturn(true);
    var service =
        new PremiumMembershipService(
            jdbc,
            tx,
            repository,
            outbox,
            clock,
            new PremiumCheckoutDestination("https://portal.example", false),
            payments,
            "pk_test_fixture");
    var api = new MembershipController(service);
    assertThat(api.get(customer).tier()).isEqualTo("STANDARD");
    assertThatThrownBy(() -> api.checkout(customer, key, Map.of("bad", true)))
        .isInstanceOf(CommerceError.class);
    assertThatThrownBy(
            () -> api.checkout(customer, key, Map.of("returnPath", "//untrusted.example")))
        .isInstanceOf(CommerceError.class);
    var body = Map.<String, Object>of("returnPath", "/account/premium");
    var checkout = api.checkout(customer, key, body);
    assertThat(api.checkout(customer, key, body)).isEqualTo(checkout);
    assertThat(api.checkout(customer, key + "2", body)).isEqualTo(checkout);
    assertThat(service.active(customer)).isFalse();
    for (var unverified : new Instant[] {null, now.plusSeconds(1)}) {
      var event =
          new PaymentPort.Result("SUCCESS", "pi_premium", "platform", "USD", 10000, unverified);
      assertThatThrownBy(() -> payments.confirmSignedWebhook(checkout.paymentId(), event))
          .isInstanceOfSatisfying(CommerceError.class, e -> assertThat(e.status()).isEqualTo(503));
      assertThat(service.active(customer)).isFalse();
      verifyNoInteractions(outbox);
    }
    var paid = new PaymentPort.Result("SUCCESS", "pi_premium", "platform", "USD", 10000, now);
    payments.confirmSignedWebhook(checkout.paymentId(), paid);
    payments.confirmSignedWebhook(checkout.paymentId(), paid);
    assertThatThrownBy(() -> api.checkout(customer, key + "3", body))
        .isInstanceOf(CommerceError.class);
    assertThat(service.active(customer)).isTrue();
    assertThat(service.validUntil(customer)).isEqualTo(Instant.parse("2027-12-16T00:00:00Z"));
    var expired =
        new PremiumMembershipService(
            jdbc,
            tx,
            repository,
            outbox,
            Clock.fixed(service.validUntil(customer), ZoneOffset.UTC),
            new PremiumCheckoutDestination("https://portal.example", false),
            payments,
            "pk_test_fixture");
    assertThat(expired.read(customer).status()).isEqualTo("EXPIRED");
    expired.expireDue();
    expired.expireDue();
    assertThat(expired.active(customer)).isFalse();
    verify(outbox).enqueue(eq("MEMBERSHIP_ACTIVATED"), eq(customer), anyString(), anyString());
    verify(outbox).enqueue(eq("MEMBERSHIP_EXPIRED"), eq(customer), anyString(), anyString());
    verifyNoMoreInteractions(outbox);
    assertThat(expired.checkout(customer, key + "3", "/account/premium").paymentId())
        .isNotEqualTo(checkout.paymentId());
  }

  private UUID pendingRefundAfterATimeout() {
    UUID refund = Ids.next();
    payments.confirm(payment, success("pi"));
    when(port.settle(refund, "REFUND", "pi", "USD", 11475))
        .thenThrow(new IllegalStateException("timeout"));
    outcomes.apply(booking, 1, "REJECTED", null, refund);
    return refund;
  }

  @Test
  void aRefundTimeoutStaysPendingAndIsNeverSentAgain() {
    pendingRefundAfterATimeout();
    settlement.resume();
    settlement.resume();
    assertThat(payments.read(customer, payment))
        .containsEntry("status", "REFUND_PENDING")
        .containsEntry("refundedAmountMinor", 0L);
    verify(port, times(1)).settle(any(), eq("REFUND"), eq("pi"), eq("USD"), eq(11475L));
  }

  @Test
  void aVerifiedLookupCompletesAPendingRefundWithoutSendingAnother() {
    var refund = pendingRefundAfterATimeout();
    when(port.lookupRefund(refund, "pi")).thenReturn(Optional.of(success("re")));
    settlement.reconcilePending();
    settlement.reconcilePending();
    assertThat(payments.read(customer, payment))
        .containsEntry("status", "REFUNDED")
        .containsEntry("refundedAmountMinor", 11475L);
    verify(port, times(1)).settle(any(), eq("REFUND"), eq("pi"), eq("USD"), eq(11475L));
  }

  @Test
  void aFailedLookupMarksTheRefundFailedAndDoesNotRetryItAutomatically() {
    var refund = pendingRefundAfterATimeout();
    when(port.lookupRefund(refund, "pi"))
        .thenReturn(Optional.of(new PaymentPort.Result("FAILED", null, "platform", "USD", 11475)));
    settlement.reconcilePending();
    settlement.resume();
    assertThat(payments.read(customer, payment))
        .containsEntry("status", "REFUND_FAILED")
        .containsEntry("refundedAmountMinor", 0L);
    verify(port, times(1)).settle(any(), eq("REFUND"), eq("pi"), eq("USD"), eq(11475L));
  }

  @Test
  void aRefundMissingForADayIsFlaggedOnceAndCanStillComplete() {
    var refund = pendingRefundAfterATimeout();
    var day = now.plus(Duration.ofHours(24));

    settlementAt(day.minusSeconds(1)).reconcilePending();
    assertThat(flaggedAt(refund)).isNull();
    settlementAt(day).reconcilePending();
    assertThat(flaggedAt(refund)).isEqualTo(Timestamp.from(day));

    // A new instance stands in for a restart: the first flag stays and nothing is sent again.
    var restarted = settlementAt(day.plusSeconds(60));
    restarted.resume();
    restarted.reconcilePending();
    assertThat(flaggedAt(refund)).isEqualTo(Timestamp.from(day));
    assertThat(payments.read(customer, payment)).containsEntry("status", "REFUND_PENDING");

    when(port.lookupRefund(refund, "pi")).thenReturn(Optional.of(success("re")));
    restarted.reconcilePending();
    assertThat(payments.read(customer, payment)).containsEntry("status", "REFUNDED");
    assertThat(flaggedAt(refund)).isEqualTo(Timestamp.from(day));
    verify(port, times(1)).settle(any(), eq("REFUND"), any(), any(), anyLong());
  }

  @Test
  void aRefundFoundOnTheDeadlineIsNotFlagged() {
    var refund = pendingRefundAfterATimeout();
    when(port.lookupRefund(refund, "pi")).thenReturn(Optional.of(success("re")));
    settlementAt(now.plus(Duration.ofHours(24))).reconcilePending();
    assertThat(payments.read(customer, payment)).containsEntry("status", "REFUNDED");
    assertThat(flaggedAt(refund)).isNull();
  }

  @Test
  void aRefundLeftByAnOlderVersionIsAgedFromItsNextCheck() {
    var refund = pendingRefundAfterATimeout();
    jdbc.update("update commerce_settlement set pending_since=null where action_id=?", refund);
    settlement.reconcilePending();
    settlementAt(now.plus(Duration.ofHours(24))).reconcilePending();
    assertThat(flaggedAt(refund)).isNotNull();
  }

  @Test
  void restartBackfillsALegacyRefundBeforeReconciliationAndKeepsThatTime() {
    var refund = pendingRefundAfterATimeout();
    jdbc.update("update commerce_settlement set pending_since=null where action_id=?", refund);
    migrate(jdbc.getDataSource(), "V16__refund_follow_up.sql");
    String query = "select pending_since from commerce_settlement where action_id=?";
    var start = jdbc.queryForObject(query, Timestamp.class, refund);
    assertThat(start).isNotNull();
    var threshold = start.toInstant().plus(Duration.ofHours(24));
    settlementAt(threshold.minusSeconds(1)).reconcilePending();
    assertThat(flaggedAt(refund)).isNull();
    migrate(jdbc.getDataSource(), "V16__refund_follow_up.sql");
    settlementAt(threshold).reconcilePending();
    assertThat(jdbc.queryForObject(query, Timestamp.class, refund)).isEqualTo(start);
    assertThat(flaggedAt(refund)).isEqualTo(Timestamp.from(threshold));
    verify(port, times(1)).settle(any(), eq("REFUND"), any(), any(), anyLong());
  }

  @Test
  void anUnexpectedLookupErrorDoesNotStopTheFlag() {
    var refund = pendingRefundAfterATimeout();
    when(port.lookupRefund(refund, "pi")).thenThrow(new UnsupportedOperationException("broken"));
    settlementAt(now.plus(Duration.ofHours(24))).reconcilePending();
    assertThat(flaggedAt(refund)).isNotNull();
    assertThat(payments.read(customer, payment)).containsEntry("status", "REFUND_PENDING");
  }

  @Test
  void overdueFlagAndProcessorFailuresLogOnlyActionAndSafeCategory() {
    var refund = pendingRefundAfterATimeout();
    String syntheticSensitiveValue = "private_synthetic_token_and_payment_payload";
    when(port.lookupRefund(refund, "pi"))
        .thenThrow(
            new IllegalStateException(
                syntheticSensitiveValue,
                new IllegalArgumentException("nested_synthetic_customer_payload")));
    var logger = (Logger) LoggerFactory.getLogger(SettlementService.class);
    var capture = new ListAppender<ILoggingEvent>();
    capture.start();
    logger.addAppender(capture);
    try {
      var day = now.plus(Duration.ofHours(24));
      settlementAt(day).reconcilePending();
      settlementAt(day.plusSeconds(60)).reconcilePending();
      assertThat(flaggedAt(refund)).isEqualTo(Timestamp.from(day));
      assertThat(capture.list)
          .filteredOn(event -> event.getFormattedMessage().contains("REFUND needs a manual check"))
          .hasSize(1);
      assertThat(capture.list)
          .filteredOn(event -> event.getFormattedMessage().contains("REFUND verification pending"))
          .hasSize(2)
          .allSatisfy(
              event -> {
                assertThat(event.getFormattedMessage())
                    .contains(refund.toString(), "PROCESSOR_LOOKUP_UNAVAILABLE")
                    .doesNotContain(syntheticSensitiveValue, "nested_synthetic_customer_payload");
                assertThat(event.getThrowableProxy()).isNull();
              });
      assertThat(payments.read(customer, payment)).containsEntry("status", "REFUND_PENDING");
      verify(port, times(1)).settle(any(), eq("REFUND"), any(), any(), anyLong());
    } finally {
      logger.detachAppender(capture);
      capture.stop();
    }
  }

  @Test
  void batchDatabaseFailureDoesNotReachTheSchedulerWithRawDiagnostics() {
    var unavailable =
        new JdbcTemplate() {
          @Override
          public java.util.List<Map<String, Object>> queryForList(String sql, Object... arguments) {
            throw new DataAccessResourceFailureException("synthetic_private_database_payload");
          }
        };
    var logger = (Logger) LoggerFactory.getLogger(SettlementService.class);
    var capture = new ListAppender<ILoggingEvent>();
    capture.start();
    logger.addAppender(capture);
    try {
      new SettlementService(unavailable, tx, port, outbox, clock).reconcilePending();
      assertThat(capture.list)
          .singleElement()
          .satisfies(
              event -> {
                assertThat(event.getFormattedMessage())
                    .isEqualTo("Settlement reconciliation deferred: DATA_ACCESS_UNAVAILABLE");
                assertThat(event.getThrowableProxy()).isNull();
              });
    } finally {
      logger.detachAppender(capture);
      capture.stop();
    }
    verify(port, never()).settle(any(), anyString(), anyString(), anyString(), anyLong());
  }

  @Test
  void manualQueueReadRacingVerifiedReconciliationDoesNotPermitAnotherRefund() throws Exception {
    var refund = pendingRefundAfterATimeout();
    var day = now.plus(Duration.ofHours(24));
    settlementAt(day).reconcilePending();
    assertThat(flaggedAt(refund)).isEqualTo(Timestamp.from(day));
    var lookupStarted = new CountDownLatch(1);
    var finishLookup = new CountDownLatch(1);
    var failure = new AtomicReference<Throwable>();
    when(port.lookupRefund(refund, "pi"))
        .thenAnswer(
            call -> {
              lookupStarted.countDown();
              if (!finishLookup.await(10, TimeUnit.SECONDS))
                throw new IllegalStateException("test timed out");
              return Optional.of(success("re"));
            });
    var reader = settlementAt(day.plusSeconds(60));
    var worker =
        Thread.ofPlatform()
            .start(
                () -> {
                  try {
                    reader.reconcilePending();
                  } catch (Throwable error) {
                    failure.set(error);
                  }
                });
    try {
      assertThat(lookupStarted.await(10, TimeUnit.SECONDS)).isTrue();
      // A human's authorized read-only queue snapshot can be stale while reconciliation runs.
      assertThat(
              jdbc.queryForList(
                  "select action_id from commerce_settlement where operation='REFUND' and status='PENDING' and flagged_at is not null",
                  UUID.class))
          .containsExactly(refund);
      // Model a separately verified final result for the same action, not a new refund request.
      settlement.resolve(refund, "REFUND", success("re"));
    } finally {
      finishLookup.countDown();
      worker.join(15000);
    }
    assertThat(worker.isAlive()).isFalse();
    assertThat(failure.get()).isNull();
    reader.resume();
    assertThat(
            jdbc.queryForList(
                "select action_id from commerce_settlement where operation='REFUND' and status='PENDING' and flagged_at is not null",
                UUID.class))
        .isEmpty();
    assertThat(
            jdbc.queryForObject(
                "select revision from commerce_settlement where action_id=? and operation='REFUND'",
                Long.class,
                refund))
        .isEqualTo(2L); // Initial pending report and exactly one final report.
    assertThat(payments.read(customer, payment))
        .containsEntry("status", "REFUNDED")
        .containsEntry("refundedAmountMinor", 11475L);
    assertThat(flaggedAt(refund)).isEqualTo(Timestamp.from(day));
    verify(port, times(1)).settle(any(), eq("REFUND"), any(), any(), anyLong());
  }

  @Test
  void unresolvedLookupFromAnotherProcessorAccountNeverCompletesOrResends() {
    var refund = pendingRefundAfterATimeout();
    when(port.account()).thenReturn("another-platform");
    settlementAt(now.plus(Duration.ofHours(24))).reconcilePending();
    settlement.resume();
    verify(port, never()).lookupRefund(refund, "pi");
    verify(port, times(1)).settle(any(), eq("REFUND"), any(), any(), anyLong());
    assertThat(payments.read(customer, payment)).containsEntry("status", "REFUND_PENDING");
  }

  private SettlementService settlementAt(Instant time) {
    return new SettlementService(jdbc, tx, port, outbox, Clock.fixed(time, ZoneOffset.UTC));
  }

  private Timestamp flaggedAt(UUID refund) {
    return jdbc.queryForObject(
        "select flagged_at from commerce_settlement where action_id=? and operation='REFUND'",
        Timestamp.class,
        refund);
  }

  @Test
  void aMismatchedLookupLeavesTheRefundPendingForLaterVerification() {
    var refund = pendingRefundAfterATimeout();
    when(port.lookupRefund(refund, "pi"))
        .thenReturn(Optional.of(new PaymentPort.Result("SUCCESS", "re", "platform", "USD", 999)));
    settlement.reconcilePending();
    verify(port).lookupRefund(refund, "pi");
    verify(port).settle(refund, "REFUND", "pi", "USD", 11475);
    assertThat(payments.read(customer, payment))
        .containsEntry("status", "REFUND_PENDING")
        .containsEntry("refundedAmountMinor", 0L);
  }

  @Test
  void aStillPendingLookupChangesNothing() {
    var refund = pendingRefundAfterATimeout();
    when(port.lookupRefund(refund, "pi"))
        .thenReturn(Optional.of(new PaymentPort.Result("PENDING", null, "platform", "USD", 11475)));
    settlement.reconcilePending();
    verify(port).lookupRefund(refund, "pi");
    verify(port).settle(refund, "REFUND", "pi", "USD", 11475);
    assertThat(payments.read(customer, payment))
        .containsEntry("status", "REFUND_PENDING")
        .containsEntry("refundedAmountMinor", 0L);
  }

  @Test
  void aPaymentCanOnlyBeReadByItsOwnerAndAnUnknownIdLooksTheSame() {
    for (var id : new UUID[] {payment, Ids.next()}) {
      var asStranger = Ids.next();
      assertThatThrownBy(() -> payments.read(asStranger, id))
          .isInstanceOfSatisfying(CommerceError.class, e -> assertThat(e.status()).isEqualTo(404));
    }
    assertThatThrownBy(() -> payments.read(customer, Ids.next()))
        .isInstanceOfSatisfying(CommerceError.class, e -> assertThat(e.status()).isEqualTo(404));
    assertThat(payments.read(customer, payment)).doesNotContainKey("customerId");
  }
}
