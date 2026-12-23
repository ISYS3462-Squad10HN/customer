package io.roomscanner.customer.commerce.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import io.roomscanner.customer.commerce.CommerceDatabaseTest;
import io.roomscanner.customer.commerce.Ids;
import io.roomscanner.customer.commerce.adapters.out.CommerceRepository;
import java.sql.Timestamp;
import java.time.*;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/** #78: the customer refund and provider recovery are persisted and published separately. */
class SettlementPublicationTest extends CommerceDatabaseTest {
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
  private final UUID refund = Ids.next();

  private java.util.List<String> settlementEvents() {
    var json = ArgumentCaptor.forClass(String.class);
    verify(outbox, atLeastOnce())
        .enqueue(eq("PAYMENT_SETTLEMENT"), eq(booking), anyString(), json.capture());
    return json.getAllValues();
  }

  private void confirmedThenCancelledWithAFailedRecovery() {
    payments.confirm(payment, success("pi"));
    when(port.settle(release, "RELEASE", "pi", "USD", 11475)).thenReturn(success("tr"));
    outcomes.apply(booking, 1, "CONFIRMED", reservation, release);
    when(port.settle(refund, "REFUND", "pi", "USD", 11475)).thenReturn(success("re"));
    when(port.settle(refund, "REVERSAL", "tr", "USD", 11475))
        .thenReturn(new PaymentPort.Result("FAILED", null, "platform", "USD", 11475));
    outcomes.apply(booking, 2, "CANCELLED_BY_PROVIDER", reservation, refund);
  }

  @Test
  void aSucceededRefundStaysSucceededWhenProviderRecoveryFails() {
    confirmedThenCancelledWithAFailedRecovery();

    assertThat(payments.read(customer, payment))
        .containsEntry("status", "REFUNDED")
        .containsEntry("refundedAmountMinor", 11475L);
    assertThat(
            jdbc.queryForList(
                "select operation||':'||status from commerce_settlement where payment_id=? order by operation",
                String.class,
                payment))
        .containsExactly("REFUND:SUCCEEDED", "RELEASE:SUCCEEDED", "REVERSAL:FAILED");
  }

  @Test
  void thePublishedRefundResultCarriesTheSameActionIdAndBothOutcomes() {
    confirmedThenCancelledWithAFailedRecovery();

    var refundEvent =
        settlementEvents().stream().filter(e -> e.contains("\"action\": \"REFUND\"")).toList();
    assertThat(refundEvent).isNotEmpty();
    var last = refundEvent.getLast();
    assertThat(last)
        .contains(refund.toString())
        .contains("\"customerRefund\": {\"status\": \"SUCCEEDED\"")
        .contains("\"providerRecovery\": {\"status\": \"FAILED\"")
        .contains("\"originSquadId\": \"SQUAD-10\"");
  }

  @Test
  void aReplayedCancellationNeverRefundsOrReversesAgain() {
    confirmedThenCancelledWithAFailedRecovery();
    outcomes.apply(booking, 2, "CANCELLED_BY_PROVIDER", reservation, refund);
    outcomes.apply(booking, 3, "CANCELLED_BY_PROVIDER", reservation, Ids.next());
    settlement.resume();

    verify(port, times(1)).settle(refund, "REFUND", "pi", "USD", 11475L);
    verify(port, times(1)).settle(refund, "REVERSAL", "tr", "USD", 11475L);
    assertThat(payments.read(customer, payment)).containsEntry("status", "REFUNDED");
  }

  @Test
  void aRefundWithNoProviderTransferReportsRecoveryNotRequired() {
    payments.confirm(payment, success("pi"));
    when(port.settle(refund, "REFUND", "pi", "USD", 11475)).thenReturn(success("re"));
    outcomes.apply(booking, 1, "REJECTED", null, refund);

    assertThat(settlementEvents().getLast()).contains("NOT_REQUIRED");
    assertThat(
            jdbc.queryForObject(
                "select count(*) from commerce_settlement where operation='REVERSAL'",
                Integer.class))
        .isZero();
  }
}
