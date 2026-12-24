package io.roomscanner.customer.commerce.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.roomscanner.customer.commerce.CommerceDatabaseTest;
import io.roomscanner.customer.commerce.CommerceError;
import io.roomscanner.customer.commerce.Ids;
import io.roomscanner.customer.commerce.adapters.out.CommerceRepository;
import io.roomscanner.customer.commerce.application.BookingCheckoutService.CheckoutRequest;
import io.roomscanner.customer.commerce.application.BookingCheckoutService.QuoteRequest;
import io.roomscanner.customer.commerce.application.OwnerQuotes.Offer;
import io.roomscanner.customer.commerce.domain.booking.BookingQuotePolicy.OwnerPrice;
import io.roomscanner.customer.commerce.domain.booking.BookingQuotePolicy.OwnerTerms;
import io.roomscanner.customer.commerce.domain.booking.BookingQuotePolicy.Stay;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Currency;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * #83: the Premium room discount follows the checked entitlement of one customer, never another.
 */
class PremiumDiscountIsolationTest extends CommerceDatabaseTest {
  private static final Instant NOW = Instant.parse("2026-12-14T03:00:00Z");
  private static final String KEY = "0000000000000001";
  private static final Currency USD = Currency.getInstance("USD");
  private final UUID member = Ids.next();
  private final UUID guest = Ids.next();
  private final Stay stay =
      new Stay(
          Ids.next(),
          Ids.next(),
          "JP-TYO",
          LocalDate.parse("2027-01-15"),
          LocalDate.parse("2027-01-17"),
          1,
          2,
          0);
  private final OwnerQuotes provider = mock(OwnerQuotes.class);
  private final PremiumMembershipService premium = mock(PremiumMembershipService.class);
  private final BookingPaymentService payments = mock(BookingPaymentService.class);
  private BookingCheckoutService service;

  @BeforeEach
  void setup() {
    service =
        new BookingCheckoutService(
            new CommerceRepository(jdbc),
            provider,
            premium,
            payments,
            tx,
            Clock.fixed(NOW, ZoneOffset.UTC));
    when(premium.validUntil(member)).thenReturn(NOW.plusSeconds(7200));
    when(provider.quote(asked(true))).thenReturn(offer(8000, 1000, "demo-premium"));
    when(provider.quote(asked(false))).thenReturn(offer(9000, 0, null));
  }

  private OwnerQuotes.Ask asked(boolean member) {
    return argThat(
        ask ->
            ask != null
                && ask.stay().equals(stay)
                && (ask.membershipValidUntil() != null) == member);
  }

  private static Offer offer(long amount, long discount, String discountId) {
    var price = new OwnerPrice(USD, amount, discount);
    return new Offer(
        "Demo hotel",
        "Twin",
        new OwnerTerms("owner-quote", price, NOW.plusSeconds(600)),
        discountId);
  }

  private QuoteRequest plain() {
    return new QuoteRequest(stay, null, null, false);
  }

  private void code(String code, org.assertj.core.api.ThrowableAssert.ThrowingCallable call) {
    assertThatThrownBy(call)
        .isInstanceOfSatisfying(CommerceError.class, e -> assertThat(e.code()).isEqualTo(code));
  }

  @Test
  void onlyTheMemberWhoseEntitlementIsCurrentReceivesTheDiscount() {
    var discounted = service.quote(member, KEY, plain());
    var full = service.quote(guest, "0000000000000002", plain());

    assertThat(discounted.discountAmountMinor()).isEqualTo(1000);
    assertThat(discounted.amountMinor()).isEqualTo(8000);
    assertThat(full.discountAmountMinor()).isZero();
    assertThat(full.amountMinor()).isEqualTo(9000);
    verify(provider).quote(asked(true));
    verify(provider).quote(asked(false));
  }

  @Test
  void theSameIdempotencyKeyNeverReplaysAnotherCustomersDiscountedQuote() {
    var discounted = service.quote(member, KEY, plain());
    var full = service.quote(guest, KEY, plain());

    assertThat(full.quoteId()).isNotEqualTo(discounted.quoteId());
    assertThat(full.discountAmountMinor()).isZero();
    assertThat(service.quote(member, KEY, plain())).isEqualTo(discounted);
  }

  @Test
  void aMembersQuoteHandleCannotBePaidOrRecoveredByAnotherCustomer() {
    var discounted = service.quote(member, KEY, plain());
    var steal = new CheckoutRequest(stay, null, discounted.quoteId(), "demo_success");

    code("QUOTE_NOT_FOUND", () -> service.checkout(guest, "0000000000000003", steal));
    code("QUOTE_NOT_FOUND", () -> service.recover(guest, discounted.quoteId()));
    verifyNoInteractions(payments);
  }

  @Test
  void aCustomerCannotNameTheDiscountWithoutBeingAMember() {
    code(
        "PRICE_CHANGED",
        () -> service.quote(guest, KEY, new QuoteRequest(stay, "demo-premium", null, false)));
    code(
        "PRICE_CHANGED",
        () ->
            service.quote(
                member, "0000000000000004", new QuoteRequest(stay, "gold-forever", null, false)));
    assertThat(jdbc.queryForObject("select count(*) from commerce_quote", Integer.class)).isZero();
  }

  @Test
  void aLapsedMembershipCannotPayTheDiscountedQuoteItWasOffered() {
    var discounted = service.quote(member, KEY, plain());
    when(premium.validUntil(member)).thenReturn(null);

    code(
        "PRICE_CHANGED",
        () ->
            service.checkout(
                member,
                "0000000000000005",
                new CheckoutRequest(stay, null, discounted.quoteId(), "demo_success")));
    verifyNoInteractions(payments);
  }
}
