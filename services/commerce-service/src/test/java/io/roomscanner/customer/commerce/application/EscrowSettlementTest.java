package io.roomscanner.customer.commerce.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import io.roomscanner.customer.commerce.CommerceDatabaseTest;
import io.roomscanner.customer.commerce.CommerceError;
import io.roomscanner.customer.commerce.Ids;
import io.roomscanner.customer.commerce.adapters.out.CommerceRepository;
import java.sql.Timestamp;
import java.time.*;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/**
 * #80 escrow trace. Authorization, capture, provider release, customer refund and recovery are
 * separate actions keyed by the owner's payment action ID. These run against the fixture ledger, so
 * they prove idempotency and ordering, not a real bank payout.
 */
class EscrowSettlementTest extends CommerceDatabaseTest {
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

  private final UUID release = Ids.next();

  private String lastSettlementJson() {
    var json = ArgumentCaptor.forClass(String.class);
    verify(outbox, atLeastOnce())
        .enqueue(eq("PAYMENT_SETTLEMENT"), eq(booking), anyString(), json.capture());
    return json.getAllValues().getLast();
  }

  private void confirmedWithAnUnansweredRelease() {
    payments.confirm(payment, success("pi"));
    when(port.settle(release, "RELEASE", "pi", "USD", 11475))
        .thenThrow(new IllegalStateException("timeout"));
    outcomes.apply(booking, 1, "CONFIRMED", reservation, release);
  }

  @Test
  void anUnansweredReleaseStaysHeldAndIsNeverTransferredTwice() {
    confirmedWithAnUnansweredRelease();
    outcomes.apply(booking, 1, "CONFIRMED", reservation, release);
    settlement.resume();
    settlement.resume();

    assertThat(payments.read(customer, payment)).containsEntry("status", "CAPTURED");
    verify(port, times(1)).settle(release, "RELEASE", "pi", "USD", 11475L);
    verify(port, never()).capture(any(), any(), any(), anyLong());
    assertThat(lastSettlementJson())
        .contains("\"paymentActionId\"")
        .contains(release.toString())
        .contains("\"action\": \"RELEASE\"")
        .contains("PENDING");
  }

  @Test
  void aLaterVerifiedReleaseSettlesOnceAndReplayChangesNothing() {
    confirmedWithAnUnansweredRelease();

    settlement.resolve(release, "RELEASE", success("tr"));
    settlement.resolve(release, "RELEASE", success("tr"));

    assertThat(payments.read(customer, payment)).containsEntry("status", "RELEASED");
    verify(outbox, times(1))
        .enqueue(eq("BOOKING_CONFIRMED"), eq(booking), anyString(), anyString());
    verify(port, times(1)).settle(release, "RELEASE", "pi", "USD", 11475L);
    assertThat(lastSettlementJson()).contains("SUCCEEDED").contains("tr");
  }

  @Test
  void aDefinitiveReleaseFailureKeepsTheFundsHeldAndIsFinal() {
    payments.confirm(payment, success("pi"));
    when(port.settle(release, "RELEASE", "pi", "USD", 11475))
        .thenReturn(new PaymentPort.Result("FAILED", null, "platform", "USD", 11475));
    outcomes.apply(booking, 1, "CONFIRMED", reservation, release);
    settlement.resolve(release, "RELEASE", success("tr"));

    assertThat(payments.read(customer, payment)).containsEntry("status", "CAPTURED");
    verify(port, times(1)).settle(release, "RELEASE", "pi", "USD", 11475L);
    assertThat(lastSettlementJson()).contains("FAILED");
  }

  /**
   * The real outbox, because its unique key is what keeps a repeat from becoming a second notice.
   */
  private void useRealOutbox() {
    var real = new CommerceOutbox(jdbc);
    payments = new BookingPaymentService(jdbc, tx, port, real, clock);
    settlement = new SettlementService(jdbc, tx, port, real, clock);
    outcomes = new BookingOutcomeService(jdbc, tx, settlement, real);
  }

  private int confirmationNotices() {
    return jdbc.queryForObject(
        "select count(*) from commerce_outbox where kind='BOOKING_CONFIRMED' and aggregate_id=?",
        Integer.class,
        booking);
  }

  private void cancellationRequested() {
    jdbc.update(
        "update commerce_booking set before_cancel=status,status='CANCELLATION_REQUESTED' where id=?",
        booking);
  }

  @Test
  void aConfirmedStayIsAnnouncedOnceWithoutWaitingForTheHotelsRelease() {
    useRealOutbox();
    confirmedWithAnUnansweredRelease();
    assertThat(payments.read(customer, payment)).containsEntry("status", "CAPTURED");
    assertThat(confirmationNotices()).isOne();

    outcomes.apply(booking, 1, "CONFIRMED", reservation, release);
    outcomes.apply(booking, 2, "CONFIRMED", reservation, release);
    settlement.resolve(release, "RELEASE", success("tr"));

    assertThat(payments.read(customer, payment)).containsEntry("status", "RELEASED");
    assertThat(confirmationNotices()).isOne();
  }

  @Test
  void aRefusedReleaseDoesNotHoldBackTheConfirmation() {
    useRealOutbox();
    payments.confirm(payment, success("pi"));
    when(port.settle(release, "RELEASE", "pi", "USD", 11475)).thenReturn(result("FAILED", null));

    outcomes.apply(booking, 1, "CONFIRMED", reservation, release);

    assertThat(confirmationNotices()).isOne();
  }

  @Test
  void aStayConfirmedDuringACancellationIsAnnouncedWhenTheHotelRefusesToCancel() {
    useRealOutbox();
    payments.confirm(payment, success("pi"));
    cancellationRequested();
    when(port.settle(release, "RELEASE", "pi", "USD", 11475))
        .thenThrow(new IllegalStateException("timeout"));
    outcomes.apply(booking, 1, "CONFIRMED", reservation, release);
    assertThat(confirmationNotices()).isZero();

    outcomes.apply(booking, 2, "CANCEL_REFUSED", reservation, null);
    assertThat(payments.read(customer, payment)).containsEntry("status", "CAPTURED");
    assertThat(confirmationNotices()).isOne();

    settlement.resolve(release, "RELEASE", success("tr"));
    assertThat(confirmationNotices()).isOne();
  }

  @Test
  void aLocallyRefusedCancellationAnnouncesTheStayBeforeTheRelease() {
    useRealOutbox();
    payments.confirm(payment, success("pi"));
    cancellationRequested();
    outcomes.apply(booking, 1, "CONFIRMED", reservation, release);
    var command =
        jdbc.queryForObject(
            """
            insert into commerce_outbox(kind,aggregate_id,dedup_key,payload)
            values('BOOKING_CANCEL',?,'cancel','{}') returning id""",
            Long.class,
            booking);

    outcomes.cancelRefused(booking, command);
    outcomes.cancelRefused(booking, command);

    assertThat(confirmationNotices()).isOne();
  }

  @Test
  void aStayCancelledBeforeTheHotelDecidedIsNeverAnnouncedAsConfirmed() {
    useRealOutbox();
    payments.confirm(payment, success("pi"));
    cancellationRequested();
    outcomes.apply(booking, 1, "CONFIRMED", reservation, release);
    UUID refund = Ids.next();
    when(port.settle(refund, "REFUND", "pi", "USD", 11475)).thenReturn(success("re"));
    outcomes.apply(booking, 2, "CANCELLED_BY_CUSTOMER", reservation, refund);

    assertThat(confirmationNotices()).isZero();
  }

  @Test
  void aReleaseResultForTheWrongAmountOrAccountIsRefusedAndStaysPending() {
    confirmedWithAnUnansweredRelease();

    for (var wrong :
        new PaymentPort.Result[] {
          new PaymentPort.Result("SUCCESS", "tr", "platform", "USD", 1),
          new PaymentPort.Result("SUCCESS", "tr", "other", "USD", 11475),
          new PaymentPort.Result("SUCCESS", "tr", "platform", "KRW", 11475),
          new PaymentPort.Result("SUCCESS", " ", "platform", "USD", 11475)
        }) {
      assertThatThrownBy(() -> settlement.resolve(release, "RELEASE", wrong))
          .isInstanceOfSatisfying(CommerceError.class, e -> assertThat(e.status()).isEqualTo(409));
    }
    assertThat(payments.read(customer, payment)).containsEntry("status", "CAPTURED");
  }

  private PaymentPort.Result result(String status, String reference) {
    return new PaymentPort.Result(status, reference, "platform", "USD", 11475);
  }

  @Test
  void aHeldPaymentIsRecordedThenCollectedOnce() {
    when(port.capture(payment, "card", "USD", 11475)).thenReturn(result("AUTHORIZED", "pi"));
    when(port.collect(payment, "pi")).thenReturn(success("pi"));

    payments.capture(payment, "card");
    payments.confirm(payment, result("AUTHORIZED", "pi"));

    assertThat(payments.read(customer, payment))
        .containsEntry("status", "CAPTURED")
        .containsEntry("authorizedAt", Timestamp.from(now));
    verify(port, times(1)).collect(payment, "pi");
    verify(port, never()).cancelHold(any(), any());
    verify(outbox, times(1)).enqueue(eq("BOOKING_CREATE"), eq(booking), anyString(), anyString());
  }

  @Test
  void aHoldWithNoCollectionAnswerIsShownAsHeldAndRecoveredLater() {
    when(port.capture(payment, "card", "USD", 11475)).thenReturn(result("AUTHORIZED", "pi"));
    when(port.collect(payment, "pi")).thenThrow(new IllegalStateException("timeout"));

    payments.capture(payment, "card");

    assertThat(payments.read(customer, payment)).containsEntry("status", "AUTHORIZED");
    // The booking contract allows only PROCESSING until the money is collected.
    assertThat(repository.find(customer, booking).paymentStatus()).isEqualTo("PROCESSING");
    verifyNoInteractions(outbox);

    when(port.lookup(payment, "pi")).thenReturn(Optional.of(success("pi")));
    paymentsAt(now.plusSeconds(61)).reconcileStale();
    assertThat(payments.read(customer, payment)).containsEntry("status", "CAPTURED");
    verify(port, times(1)).capture(any(), any(), any(), anyLong());
  }

  private BookingPaymentService paymentsAt(Instant when) {
    return new BookingPaymentService(jdbc, tx, port, outbox, Clock.fixed(when, ZoneOffset.UTC));
  }

  @Test
  void aHoldFoundAfterTheQuoteExpiredIsCancelledAndNeverCollected() {
    when(port.capture(payment, "card", "USD", 11475)).thenThrow(new IllegalStateException("lost"));
    payments.capture(payment, "card");
    when(port.lookup(payment, null)).thenReturn(Optional.of(result("AUTHORIZED", "pi")));
    when(port.cancelHold(payment, "pi")).thenReturn(result("DECLINED", "pi"));

    paymentsAt(now.plusSeconds(61)).reconcileStale();

    assertThat(payments.read(customer, payment)).containsEntry("status", "FAILED");
    assertThat(repository.find(customer, booking).status()).isEqualTo("REJECTED");
    verify(port, never()).collect(any(), any());
    verifyNoInteractions(outbox);
  }

  @Test
  void aHoldIsCancelledWhenTooLittleTimeIsLeftToCollectIt() {
    when(port.cancelHold(payment, "pi")).thenReturn(result("DECLINED", "pi"));

    paymentsAt(now.plusSeconds(55)).confirm(payment, result("AUTHORIZED", "pi"));

    verify(port, never()).collect(any(), any());
    assertThat(payments.read(customer, payment)).containsEntry("status", "FAILED");
  }

  @Test
  void moneyCollectedTooLateIsKeptAsEvidenceAndNotShownAsOnlyHeld() {
    var late = now.plusSeconds(60);
    when(port.collect(payment, "pi")).thenThrow(new IllegalStateException("timeout"));
    paymentsAt(now.plusSeconds(40)).confirm(payment, result("AUTHORIZED", "pi"));

    paymentsAt(now.plusSeconds(61)).confirm(payment, captured("pi", late));

    assertThat(payments.read(customer, payment)).containsEntry("status", "PROCESSING");
    assertThat(
            jdbc.queryForObject(
                "select reconciliation_capture_at from commerce_payment where id=?",
                Timestamp.class,
                payment))
        .isEqualTo(Timestamp.from(late));
    verifyNoInteractions(outbox);
  }

  private void released() {
    payments.confirm(payment, success("pi"));
    when(port.settle(release, "RELEASE", "pi", "USD", 11475)).thenReturn(success("tr"));
    outcomes.apply(booking, 1, "CONFIRMED", reservation, release);
  }

  private SettlementService settlementAt(Instant when) {
    return new SettlementService(jdbc, tx, port, outbox, Clock.fixed(when, ZoneOffset.UTC));
  }

  @Test
  void aReleaseThatCouldNotBeSentWaitsAndIsTriedAgainLater() {
    payments.confirm(payment, success("pi"));
    when(port.settle(release, "RELEASE", "pi", "USD", 11475))
        .thenReturn(result("NOT_SENT", null))
        .thenReturn(success("tr"));
    outcomes.apply(booking, 1, "CONFIRMED", reservation, release);
    settlement.resume();
    assertThat(payments.read(customer, payment)).containsEntry("status", "CAPTURED");
    verify(port, times(1)).settle(release, "RELEASE", "pi", "USD", 11475);
    verify(outbox, never())
        .enqueue(eq("PAYMENT_SETTLEMENT"), any(), anyString(), contains("FAILED"));

    settlementAt(now.plusSeconds(61)).resume();

    assertThat(payments.read(customer, payment)).containsEntry("status", "RELEASED");
    verify(port, times(2)).settle(release, "RELEASE", "pi", "USD", 11475);
  }

  @Test
  void aReleaseThatWasNeverSentIsDroppedWhenTheBookingIsRefunded() {
    UUID refund = Ids.next();
    payments.confirm(payment, success("pi"));
    when(port.settle(refund, "REFUND", "pi", "USD", 11475)).thenReturn(success("re"));
    // The refund is authorized while the release is still being prepared.
    when(port.settle(release, "RELEASE", "pi", "USD", 11475))
        .thenAnswer(
            sending -> {
              outcomes.apply(booking, 2, "CANCELLED_BY_PROVIDER", reservation, refund);
              return result("NOT_SENT", null);
            });
    outcomes.apply(booking, 1, "CONFIRMED", reservation, release);
    settlementAt(now.plusSeconds(120)).resume();

    verify(port, times(1)).settle(release, "RELEASE", "pi", "USD", 11475);
    verify(port, never()).settle(any(), eq("REVERSAL"), any(), any(), anyLong());
    assertThat(lastSettlementJson()).contains("REFUND").contains("NOT_REQUIRED");
  }

  @Test
  void aLostReleaseReplyIsFinishedByLookupWithoutASecondTransfer() {
    confirmedWithAnUnansweredRelease();
    when(port.lookupTransfer(release, "RELEASE", "pi", null))
        .thenReturn(Optional.of(success("tr")));

    settlement.reconcilePending();
    settlement.reconcilePending();

    assertThat(payments.read(customer, payment)).containsEntry("status", "RELEASED");
    verify(port, times(1)).settle(release, "RELEASE", "pi", "USD", 11475);
    verify(outbox, times(1))
        .enqueue(eq("BOOKING_CONFIRMED"), eq(booking), anyString(), anyString());
  }

  @Test
  void aLostReversalReplyIsFinishedByLookup() {
    UUID refund = Ids.next();
    released();
    when(port.settle(refund, "REFUND", "pi", "USD", 11475)).thenReturn(success("re"));
    when(port.settle(refund, "REVERSAL", "tr", "USD", 11475))
        .thenThrow(new IllegalStateException("timeout"));
    outcomes.apply(booking, 2, "CANCELLED_BY_PROVIDER", reservation, refund);
    assertThat(lastSettlementJson()).contains("PENDING");
    when(port.lookupTransfer(refund, "REVERSAL", "tr", null))
        .thenReturn(Optional.of(success("trr")));

    settlement.reconcilePending();

    assertThat(lastSettlementJson()).contains("trr").doesNotContain("PENDING");
    verify(port, times(1)).settle(refund, "REVERSAL", "tr", "USD", 11475);
  }

  private static final Instant AFTER_CHECK_OUT = Instant.parse("2027-01-19T00:00:00Z");

  @Test
  void theHotelIsPaidOutOnceAndOnlyAfterCheckOut() {
    released();
    when(port.settle(release, "PAYOUT", "tr", "USD", 11475)).thenReturn(result("PENDING", "po"));
    settlementAt(Instant.parse("2027-01-18T23:59:59Z")).resume();
    verify(port, never()).settle(any(), eq("PAYOUT"), any(), any(), anyLong());

    var later = settlementAt(AFTER_CHECK_OUT);
    later.resume();
    later.resume();
    assertThat(payments.read(customer, payment)).containsEntry("status", "RELEASED");
    when(port.lookupTransfer(release, "PAYOUT", "tr", "po")).thenReturn(Optional.of(success("po")));
    later.reconcilePending();

    assertThat(payments.read(customer, payment))
        .containsEntry("status", "PAID_OUT")
        .containsEntry("paidOutAt", Timestamp.from(AFTER_CHECK_OUT));
    assertThat(repository.find(customer, booking).paymentStatus()).isEqualTo("PAID_OUT");
    verify(port, times(1)).settle(release, "PAYOUT", "tr", "USD", 11475);
    // The partner contract has no payout message.
    verify(outbox, never()).enqueue(any(), any(), anyString(), contains("PAYOUT"));
  }

  @Test
  void aPayoutThatWasNotSentIsDroppedByARefund() {
    UUID refund = Ids.next();
    released();
    when(port.settle(release, "PAYOUT", "tr", "USD", 11475)).thenReturn(result("NOT_SENT", null));
    settlementAt(AFTER_CHECK_OUT).resume();
    when(port.settle(refund, "REFUND", "pi", "USD", 11475)).thenReturn(success("re"));
    when(port.settle(refund, "REVERSAL", "tr", "USD", 11475)).thenReturn(success("trr"));

    outcomes.apply(booking, 2, "CANCELLED_BY_PROVIDER", reservation, refund);
    settlementAt(AFTER_CHECK_OUT.plusSeconds(120)).resume();

    verify(port, times(1)).settle(release, "PAYOUT", "tr", "USD", 11475);
    assertThat(payments.read(customer, payment)).containsEntry("status", "REFUNDED");
  }

  @Test
  void aWaitingPayoutIsNotSentWhileACancellationIsBeingDecided() {
    released();
    when(port.settle(release, "PAYOUT", "tr", "USD", 11475)).thenReturn(result("NOT_SENT", null));
    settlementAt(AFTER_CHECK_OUT).resume();
    jdbc.update(
        "update commerce_booking set status='CANCELLATION_REQUESTED',before_cancel='CONFIRMED' where id=?",
        booking);

    settlementAt(AFTER_CHECK_OUT.plusSeconds(120)).resume();

    verify(port, times(1)).settle(release, "PAYOUT", "tr", "USD", 11475);
  }

  @Test
  void aPassThatStopsAfterTheRefundLeavesTheReversalReadyToSend() {
    UUID refund = Ids.next();
    released();
    // An unusable refund result stops this pass the way a crash would.
    when(port.settle(refund, "REFUND", "pi", "USD", 11475))
        .thenReturn(new PaymentPort.Result("SUCCESS", "re", "other", "USD", 11475));
    when(port.settle(refund, "REVERSAL", "tr", "USD", 11475)).thenReturn(success("trr"));
    assertThatThrownBy(
            () -> outcomes.apply(booking, 2, "CANCELLED_BY_PROVIDER", reservation, refund))
        .isInstanceOf(CommerceError.class);

    settlement.resume();

    verify(port, times(1)).settle(refund, "REFUND", "pi", "USD", 11475);
    verify(port, times(1)).settle(refund, "REVERSAL", "tr", "USD", 11475);
  }

  private Object settlementValue(String column, String operation) {
    return jdbc.queryForMap(
            "select * from commerce_settlement where payment_id=? and operation=?",
            payment,
            operation)
        .get(column);
  }

  @Test
  void anAcceptedPayoutFoundByLookupKeepsItsReferenceAndIsNotFlagged() {
    released();
    when(port.settle(release, "PAYOUT", "tr", "USD", 11475))
        .thenThrow(new IllegalStateException("timeout"));
    when(port.lookupTransfer(release, "PAYOUT", "tr", null))
        .thenReturn(Optional.of(result("PENDING", "po")));
    settlementAt(AFTER_CHECK_OUT).resume();

    settlementAt(AFTER_CHECK_OUT.plus(Duration.ofDays(2))).reconcilePending();

    assertThat(settlementValue("result_reference", "PAYOUT")).isEqualTo("po");
    assertThat(settlementValue("flagged_at", "PAYOUT")).isNull();
  }

  @Test
  void aBankPayoutStillUnfinishedAfterAWeekIsFlaggedAndStillRead() {
    released();
    when(port.settle(release, "PAYOUT", "tr", "USD", 11475)).thenReturn(result("PENDING", "po"));
    settlementAt(AFTER_CHECK_OUT).resume();
    when(port.lookupTransfer(release, "PAYOUT", "tr", "po"))
        .thenThrow(new IllegalStateException("unreadable"));

    settlementAt(AFTER_CHECK_OUT.plus(Duration.ofDays(6))).reconcilePending();
    assertThat(settlementValue("flagged_at", "PAYOUT")).isNull();
    settlementAt(AFTER_CHECK_OUT.plus(Duration.ofDays(8))).reconcilePending();
    assertThat(settlementValue("flagged_at", "PAYOUT")).isNotNull();

    doReturn(Optional.of(success("po"))).when(port).lookupTransfer(release, "PAYOUT", "tr", "po");
    settlementAt(AFTER_CHECK_OUT.plus(Duration.ofDays(9))).reconcilePending();
    assertThat(payments.read(customer, payment)).containsEntry("status", "PAID_OUT");
  }

  /** Copies this confirmed booking, so many bookings wait for one processor. */
  private void waitingForACancellation(int bookings) {
    for (int n = 0; n < bookings; n++) {
      UUID other = Ids.next(), otherPayment = Ids.next(), quote = Ids.next();
      jdbc.update(
          """
          insert into commerce_quote select (jsonb_populate_record(q,jsonb_build_object(
            'id',?::text,'order_id',?::text))).*
          from commerce_quote q join commerce_booking b on b.quote_id=q.id where b.id=?
          """,
          quote,
          other,
          booking);
      jdbc.update(
          """
          insert into commerce_booking select (jsonb_populate_record(b,jsonb_build_object(
            'id',?::text,'payment_id',?::text,'quote_id',?::text,'provider_booking_id',null,
            'status','CANCELLATION_REQUESTED','before_cancel','CONFIRMED'))).*
          from commerce_booking b where id=?
          """,
          other,
          otherPayment,
          quote,
          booking);
      jdbc.update(
          """
          insert into commerce_payment select (jsonb_populate_record(p,jsonb_build_object(
            'id',?::text,'booking_id',?::text,'provider_reference',?::text))).*
          from commerce_payment p where id=?
          """,
          otherPayment,
          other,
          "pi_" + n,
          payment);
      jdbc.update(
          """
          insert into commerce_settlement(action_id,operation,payment_id,original_reference)
          values(?,'RELEASE',?,?)
          """,
          Ids.next(),
          otherPayment,
          "pi_" + n);
    }
  }

  @Test
  void actionsWaitingForACancellationNeverBlockAReadyOneEvenAfterARestart() {
    payments.confirm(payment, success("pi"));
    waitingForACancellation(30);
    when(port.settle(release, "RELEASE", "pi", "USD", 11475))
        .thenReturn(result("NOT_SENT", null))
        .thenReturn(success("tr"));
    outcomes.apply(booking, 1, "CONFIRMED", reservation, release);

    settlementAt(now.plusSeconds(61)).resume();

    assertThat(payments.read(customer, payment)).containsEntry("status", "RELEASED");
    verify(port, never()).settle(any(), any(), startsWith("pi_"), any(), anyLong());
  }

  @Test
  void moneyTakenBackOrPaidOutMustBeTheMoneyThatWasTransferred() {
    payments.confirm(payment, success("pi"));
    var sent = new PaymentPort.Moved("AUD", 17000, "acct_hotel");
    when(port.settle(release, "RELEASE", "pi", "USD", 11475)).thenReturn(success("tr", sent));
    outcomes.apply(booking, 1, "CONFIRMED", reservation, release);
    when(port.settle(release, "PAYOUT", "tr", "USD", 11475))
        .thenThrow(new IllegalStateException("timeout"));
    settlementAt(AFTER_CHECK_OUT).resume();

    for (var wrong :
        new PaymentPort.Moved[] {
          new PaymentPort.Moved("AUD", 1, "acct_hotel"),
          new PaymentPort.Moved("USD", 17000, "acct_hotel"),
          new PaymentPort.Moved("AUD", 17000, "acct_other")
        })
      assertThatThrownBy(() -> settlement.resolve(release, "PAYOUT", success("po", wrong)))
          .isInstanceOf(CommerceError.class);
    assertThat(payments.read(customer, payment)).containsEntry("status", "RELEASED");

    settlement.resolve(release, "PAYOUT", success("po", sent));
    assertThat(payments.read(customer, payment)).containsEntry("status", "PAID_OUT");
    assertThat(settlementValue("moved_amount_minor", "RELEASE")).isEqualTo(17000L);
    assertThat(settlementValue("moved_account", "PAYOUT")).isEqualTo("acct_hotel");
  }

  private PaymentPort.Result success(String reference, PaymentPort.Moved moved) {
    return new PaymentPort.Result(
        "SUCCESS", reference, "platform", "USD", 11475, null, null, moved);
  }

  /**
   * The state V18 leaves for a release that was never requested before its booking was refunded.
   */
  @Test
  void aReleaseNeverRequestedBeforeTheRefundIsClosedAndTheProviderIsTold() {
    UUID refund = Ids.next();
    payments.confirm(payment, success("pi"));
    when(port.settle(refund, "REFUND", "pi", "USD", 11475)).thenReturn(success("re"));
    outcomes.apply(booking, 1, "CANCELLED_BY_PROVIDER", reservation, refund);
    jdbc.update(
        "insert into commerce_settlement(action_id,operation,payment_id,original_reference) values(?,'RELEASE',?,'pi')",
        release,
        payment);
    assertThat(jdbc.queryForObject("select status from commerce_payment", String.class))
        .isEqualTo("REFUNDED");

    settlement.resume();
    settlement.resume();

    assertThat(settlementValue("status", "RELEASE")).isEqualTo("FAILED");
    assertThat(settlementValue("action_id", "RELEASE")).isEqualTo(release);
    assertThat(lastSettlementJson()).contains("REFUND").contains("NOT_REQUIRED").contains("re");
    assertThat(settlementValue("revision", "RELEASE")).isEqualTo(1L);
    verify(port, never()).settle(any(), eq("RELEASE"), any(), any(), anyLong());
    verify(port, never()).settle(any(), eq("REVERSAL"), any(), any(), anyLong());
  }

  @Test
  void anActionThatCannotBeSentForADayIsFlagged() {
    payments.confirm(payment, success("pi"));
    when(port.settle(release, "RELEASE", "pi", "USD", 11475)).thenReturn(result("NOT_SENT", null));
    outcomes.apply(booking, 1, "CONFIRMED", reservation, release);
    settlementAt(now.plus(Duration.ofHours(12))).resume();

    settlementAt(now.plus(Duration.ofHours(25))).reconcilePending();

    assertThat(settlementValue("status", "RELEASE")).isEqualTo("READY");
    assertThat(settlementValue("flagged_at", "RELEASE")).isNotNull();
  }

  @Test
  void aReleaseActionCannotBeAuthorizedForAnUnknownOrUncapturedPayment() {
    assertThatThrownBy(() -> settlement.authorize(Ids.next(), "RELEASE", release))
        .isInstanceOfSatisfying(
            CommerceError.class, e -> assertThat(e.code()).isEqualTo("SETTLEMENT_CONFLICT"));
    assertThatThrownBy(() -> settlement.authorize(payment, "RELEASE", release))
        .isInstanceOfSatisfying(
            CommerceError.class, e -> assertThat(e.code()).isEqualTo("SETTLEMENT_CONFLICT"));
    assertThatThrownBy(() -> settlement.authorize(payment, "RELEASE", null))
        .isInstanceOf(CommerceError.class);
  }
}
