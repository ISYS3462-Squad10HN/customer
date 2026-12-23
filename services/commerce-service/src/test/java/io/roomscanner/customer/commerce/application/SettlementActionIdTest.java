package io.roomscanner.customer.commerce.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import io.roomscanner.customer.commerce.CommerceDatabaseTest;
import io.roomscanner.customer.commerce.CommerceError;
import io.roomscanner.customer.commerce.Ids;
import java.sql.Timestamp;
import java.time.*;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** #78: a PP payment action ID names one decision, so it can never authorize two operations. */
class SettlementActionIdTest extends CommerceDatabaseTest {
  final UUID customer = Ids.next();
  final UUID booking = Ids.next();
  final UUID payment = Ids.next();
  final Instant now = Instant.parse("2026-12-16T00:00:00Z");
  final Clock clock = Clock.fixed(now, ZoneOffset.UTC);
  final DemoPaymentProcessor port = mock(DemoPaymentProcessor.class);
  final CommerceOutbox outbox = mock(CommerceOutbox.class);
  BookingPaymentService payments;
  SettlementService settlement;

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
    insertPayment(booking, payment);
  }

  private void insertPayment(UUID booking, UUID payment) {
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

  private int rows(String operation, UUID action) {
    return jdbc.queryForObject(
        "select count(*) from commerce_settlement where action_id=? and operation=?",
        Integer.class,
        action,
        operation);
  }

  private void conflict(org.assertj.core.api.ThrowableAssert.ThrowingCallable call) {
    assertThatThrownBy(call)
        .isInstanceOfSatisfying(
            CommerceError.class,
            e -> {
              assertThat(e.status()).isEqualTo(409);
              assertThat(e.code()).isEqualTo("SETTLEMENT_CONFLICT");
            });
  }

  @Test
  void concurrentDecisionsAcrossBookingsCanOnlyClaimOneAction() throws Exception {
    UUID other = Ids.next(), action = Ids.next();
    insertPayment(Ids.next(), other);
    payments.confirm(payment, success("pi"));
    payments.confirm(other, success("pi_other"));
    var start = new java.util.concurrent.CyclicBarrier(2);
    try (var threads = java.util.concurrent.Executors.newFixedThreadPool(2)) {
      var release = threads.submit(() -> claim(start, payment, "RELEASE", action));
      var refund = threads.submit(() -> claim(start, other, "REFUND", action));
      assertThat(release.get()).isNotEqualTo(refund.get());
    }
    assertThat(rows("RELEASE", action) + rows("REFUND", action)).isOne();
  }

  private boolean claim(
      java.util.concurrent.CyclicBarrier start, UUID id, String operation, UUID action)
      throws Exception {
    start.await(10, java.util.concurrent.TimeUnit.SECONDS);
    try {
      settlement.authorize(id, operation, action);
      return true;
    } catch (CommerceError conflict) {
      assertThat(conflict.status()).isEqualTo(409);
      assertThat(conflict.code()).isEqualTo("SETTLEMENT_CONFLICT");
      return false;
    }
  }

  @Test
  void aReleaseActionIdCannotAlsoAuthorizeARefund() {
    UUID action = Ids.next();
    payments.confirm(payment, success("pi"));
    settlement.authorize(payment, "RELEASE", action);

    conflict(() -> settlement.authorize(payment, "REFUND", action));

    assertThat(rows("REFUND", action)).isZero();
    assertThat(payments.read(customer, payment)).containsEntry("status", "CAPTURED");
  }

  @Test
  void aRefundActionIdCannotAlsoAuthorizeARelease() {
    UUID action = Ids.next();
    payments.confirm(payment, success("pi"));
    settlement.authorize(payment, "REFUND", action);

    conflict(() -> settlement.authorize(payment, "RELEASE", action));

    assertThat(rows("RELEASE", action)).isZero();
  }

  @Test
  void replayingTheSameDecisionStaysIdempotentAfterRecoveryReusedTheRefundId() {
    UUID release = Ids.next(), refund = Ids.next();
    payments.confirm(payment, success("pi"));
    settlement.authorize(payment, "RELEASE", release);
    jdbc.update(
        "update commerce_settlement set status='SUCCEEDED',result_reference='tr' where action_id=?",
        release);
    settlement.authorize(payment, "REFUND", refund);

    assertThat(rows("REVERSAL", refund)).isOne();
    settlement.authorize(payment, "REFUND", refund);
    settlement.authorize(payment, "RELEASE", release);

    assertThat(rows("REFUND", refund)).isOne();
    assertThat(rows("RELEASE", release)).isOne();
    assertThat(rows("REVERSAL", refund)).isOne();
  }
}
