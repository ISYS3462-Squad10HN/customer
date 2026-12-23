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
    verify(outbox, never()).enqueue(eq("BOOKING_CONFIRMED"), any(), anyString(), anyString());
    assertThat(lastSettlementJson())
        .contains("\"paymentActionId\"")
        .contains(release.toString())
        .contains("\"action\": \"RELEASE\"")
        .contains("PENDING");
  }

  @Test
  void aLaterVerifiedReleaseConfirmsOnceAndReplayChangesNothing() {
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
    verify(outbox, never()).enqueue(eq("BOOKING_CONFIRMED"), any(), anyString(), anyString());
    verify(port, times(1)).settle(release, "RELEASE", "pi", "USD", 11475L);
    assertThat(lastSettlementJson()).contains("FAILED");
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
    verify(outbox, never()).enqueue(eq("BOOKING_CONFIRMED"), any(), anyString(), anyString());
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
