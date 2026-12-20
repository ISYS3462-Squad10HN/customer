package io.roomscanner.customer.commerce.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.roomscanner.customer.commerce.CommerceDatabaseTest;
import io.roomscanner.customer.commerce.CommerceError;
import io.roomscanner.customer.commerce.Ids;
import io.roomscanner.customer.commerce.adapters.out.CommerceRepository;
import io.roomscanner.customer.commerce.application.PartnerCheckout.Event;
import io.roomscanner.customer.commerce.application.PartnerCheckout.Order;
import io.roomscanner.customer.commerce.application.PartnerCheckout.QuoteRequest;
import io.roomscanner.customer.commerce.domain.booking.BookingQuotePolicy.Stay;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class PartnerCheckoutTest extends CommerceDatabaseTest {
  private static final Clock CLOCK =
      Clock.fixed(Instant.parse("2026-12-18T00:00:00Z"), ZoneOffset.UTC);
  private static final ZoneId HOTEL = ZoneId.of("Asia/Ho_Chi_Minh");
  private static final UUID PROVIDER = UUID.fromString("10b585c2-146d-4be1-aefb-bffe77ba0749");
  private static final UUID ROOM = UUID.fromString("8cc667ad-ddec-470a-98b5-a21a8eac2994");

  private final UUID customer = Ids.next();
  private PartnerCheckout checkout;

  @BeforeEach
  void setUp() {
    checkout = checkoutAt(CLOCK.instant());
  }

  @Test
  void acceptsOwnerPaymentAtQuoteExpiry() {
    Order quoted = quote();
    PartnerCheckout atExpiry = checkoutAt(quoted.expiresAt());

    Order paid =
        atExpiry.apply(
            customer,
            quoted.orderId(),
            UUID.randomUUID().toString(),
            event(quoted, "OWNER_PAID", quoted.fundsVersion()));

    assertThat(paid.status()).isEqualTo("PENDING_APPROVAL");
    assertThat(paid.paymentStatus()).isEqualTo("PAID");
  }

  @Test
  void rejectsOwnerPaymentAfterQuoteExpiry() {
    Order quoted = quote();
    PartnerCheckout afterExpiry = checkoutAt(quoted.expiresAt().plusNanos(1));

    assertThatThrownBy(
            () ->
                afterExpiry.apply(
                    customer,
                    quoted.orderId(),
                    UUID.randomUUID().toString(),
                    event(quoted, "OWNER_PAID", quoted.fundsVersion())))
        .isInstanceOfSatisfying(
            CommerceError.class, error -> assertThat(error.code()).isEqualTo("QUOTE_EXPIRED"));
    assertThat(checkout.get(customer, quoted.orderId()).paymentStatus()).isEqualTo("UNPAID");
  }

  @Test
  void requiresTheCurrentFundsVersionAsTheCasToken() {
    Order quoted = quote();

    assertThatThrownBy(
            () ->
                checkout.apply(
                    customer,
                    quoted.orderId(),
                    UUID.randomUUID().toString(),
                    event(quoted, "OWNER_PAID", quoted.fundsVersion() + 1)))
        .isInstanceOfSatisfying(
            CommerceError.class, error -> assertThat(error.code()).isEqualTo("ORDER_CHANGED"));
  }

  @Test
  void manualCompletionAfterRefundFailureIsFinalAcrossRestart() {
    Order refundPending = startRefund();
    Order refundFailed = apply(refundPending, "REFUND_FAILED", refundPending.fundsVersion());
    Order manuallyRefunded = apply(refundFailed, "REFUNDED", refundFailed.fundsVersion());

    PartnerCheckout restarted = checkoutAt(CLOCK.instant());
    Order lateFailure =
        restarted.apply(
            customer,
            manuallyRefunded.orderId(),
            UUID.randomUUID().toString(),
            event(manuallyRefunded, "REFUND_FAILED", manuallyRefunded.fundsVersion()));

    assertThat(manuallyRefunded.paymentStatus()).isEqualTo("REFUNDED");
    assertThat(lateFailure).isEqualTo(manuallyRefunded);
    assertThat(
            jdbc.queryForObject(
                "select manual_refund_completed from commerce_demo_partner where id=?",
                Boolean.class,
                manuallyRefunded.orderId()))
        .isTrue();
  }

  private Order quote() {
    LocalDate today = LocalDate.now(CLOCK.withZone(HOTEL));
    return checkout.quote(
        customer,
        UUID.randomUUID().toString(),
        new QuoteRequest(
            new Stay(PROVIDER, ROOM, "VN-HAN", today.plusDays(8), today.plusDays(10), 1, 2, 0),
            null));
  }

  @Test
  void delayOnTheBrokerDoesNotChangeThePaymentOrCancellationDeadline() {
    var quoted = quote();
    var deadline = quoted.checkInDate().atStartOfDay(HOTEL).toInstant();
    var delayed = checkoutAt(deadline.plusSeconds(60));
    var paid =
        delayed.apply(
            customer,
            quoted.orderId(),
            Ids.next().toString(),
            event(quoted, "OWNER_PAID", 0),
            quoted.expiresAt());
    var confirmed = apply(paid, "BOOKING_CONFIRMED", paid.fundsVersion());
    var cancel = event(confirmed, "CANCEL", confirmed.fundsVersion());
    assertThatThrownBy(
            () ->
                delayed.apply(customer, quoted.orderId(), Ids.next().toString(), cancel, deadline))
        .isInstanceOfSatisfying(
            CommerceError.class,
            error -> assertThat(error.code()).isEqualTo("CANCELLATION_NOT_ALLOWED"));
    var accepted =
        delayed.apply(
            customer, quoted.orderId(), Ids.next().toString(), cancel, deadline.minusSeconds(1));
    assertThat(accepted.requestedAt()).isEqualTo(deadline.minusSeconds(1));
    assertThat(accepted.paymentStatus()).isEqualTo("REFUND_PENDING");
  }

  private Order startRefund() {
    Order quoted = quote();
    Order paid = apply(quoted, "OWNER_PAID", quoted.fundsVersion());
    return apply(paid, "CANCEL", paid.fundsVersion());
  }

  private Order apply(Order order, String action, long version) {
    return checkout.apply(
        customer, order.orderId(), UUID.randomUUID().toString(), event(order, action, version));
  }

  private PartnerCheckout checkoutAt(Instant instant) {
    return new PartnerCheckout(
        jdbc, new CommerceRepository(jdbc), Clock.fixed(instant, ZoneOffset.UTC));
  }

  private static Event event(Order order, String action, long version) {
    return new Event(action, order.quoteId(), order.paymentSessionId(), version);
  }
}
