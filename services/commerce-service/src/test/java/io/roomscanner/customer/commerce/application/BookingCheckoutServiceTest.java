package io.roomscanner.customer.commerce.application;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import io.roomscanner.customer.commerce.CommerceDatabaseTest;
import io.roomscanner.customer.commerce.CommerceError;
import io.roomscanner.customer.commerce.Ids;
import io.roomscanner.customer.commerce.adapters.in.BookingController;
import io.roomscanner.customer.commerce.adapters.out.CommerceRepository;
import io.roomscanner.customer.commerce.application.BookingCheckoutService.*;
import io.roomscanner.customer.commerce.application.OwnerQuotes.Offer;
import io.roomscanner.customer.commerce.domain.booking.BookingQuotePolicy.OwnerPrice;
import io.roomscanner.customer.commerce.domain.booking.BookingQuotePolicy.OwnerTerms;
import io.roomscanner.customer.commerce.domain.booking.BookingQuotePolicy.Stay;
import java.time.*;
import java.util.Currency;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.env.MockEnvironment;

class BookingCheckoutServiceTest extends CommerceDatabaseTest {
  private static final Instant NOW = Instant.parse("2026-12-14T03:00:00Z");
  private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
  private static final String KEY = "0000000000000001";
  private static final String SECOND = "0000000000000002";
  private static final Offer OFFER = offer("Twin", "USD", 9000);

  private static Offer offer(String room, String currency, long amount) {
    var price = new OwnerPrice(Currency.getInstance(currency), amount, 0);
    var terms = new OwnerTerms("owner-quote", price, NOW.plusSeconds(600));
    return new Offer("Demo hotel", room, terms, null);
  }

  private final UUID customer = Ids.next();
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
  private final QuoteRequest request = new QuoteRequest(stay, null, null, false);
  private final OwnerQuotes provider = mock(OwnerQuotes.class);
  private final PremiumMembershipService premium = mock(PremiumMembershipService.class);
  private final BookingPaymentService payments = mock(BookingPaymentService.class);
  private BookingCheckoutService service;

  private BookingCheckoutService restart(Clock clock) {
    return new BookingCheckoutService(
        new CommerceRepository(jdbc), provider, premium, payments, tx, clock);
  }

  @BeforeEach
  void setup() {
    service = restart(CLOCK);
    when(provider.quote(argThat(ask -> ask != null && ask.stay().equals(stay)))).thenReturn(OFFER);
  }

  private CheckoutRequest charge(Price price) {
    return new CheckoutRequest(stay, null, price.quoteId(), "demo_success");
  }

  private void error(String code, org.assertj.core.api.ThrowableAssert.ThrowingCallable operation) {
    assertThatThrownBy(operation)
        .isInstanceOfSatisfying(CommerceError.class, e -> assertThat(e.code()).isEqualTo(code));
  }

  @Test
  void rejectsInvalidInputsAndUnownedReads() {
    var price = service.quote(customer, KEY, request);
    assertThat(price.quoteId().version()).isEqualTo(7);
    assertThat(service.quote(customer, KEY, request)).isEqualTo(price);
    error(
        "IDEMPOTENCY_CONFLICT",
        () -> service.quote(customer, KEY, new QuoteRequest(stay, null, price.quoteId(), false)));
    error("QUOTE_NOT_FOUND", () -> service.checkout(Ids.next(), KEY, charge(price)));
    error("NOT_FOUND", () -> service.recover(customer, price.quoteId()));
    error("NOT_FOUND", () -> service.recoverBooking(customer, price.quoteId()));
    error("VALIDATION_FAILED", () -> service.quote(customer, "short", request));
    error(
        "VALIDATION_FAILED",
        () -> service.quote(customer, SECOND, new QuoteRequest(stay, null, null, true)));
    error(
        "PRICE_CHANGED",
        () -> service.quote(customer, SECOND, new QuoteRequest(stay, "unknown", null, false)));
    error(
        "PRICE_CHANGED",
        () ->
            service.checkout(
                customer, KEY, new CheckoutRequest(stay, "invalid", price.quoteId(), "test")));
    error(
        "QUOTE_EXPIRED",
        () ->
            restart(Clock.fixed(price.expiresAt(), ZoneOffset.UTC))
                .checkout(customer, KEY, charge(price)));
    error(
        "VALIDATION_FAILED",
        () ->
            restart(Clock.fixed(NOW.plus(40, java.time.temporal.ChronoUnit.DAYS), ZoneOffset.UTC))
                .quote(customer, SECOND, request));
    var partner =
        new Stay(
            stay.providerId(),
            stay.roomId(),
            "VN-HAN",
            stay.checkInDate(),
            stay.checkOutDate(),
            1,
            2,
            0);
    error(
        "SERVICE_UNAVAILABLE",
        () -> service.quote(customer, SECOND, new QuoteRequest(partner, null, null, false)));
    verifyNoInteractions(payments);
  }

  @Test
  void drainAndMissingCardConfigurationRefuseOnlyNewBookingClaims() {
    var price = service.quote(customer, KEY, request);
    var card = new CheckoutRequest(stay, null, price.quoteId(), "ctoken_fixture");
    org.springframework.test.util.ReflectionTestUtils.setField(service, "demo", false);
    error("CARD_PAYMENTS_OFF", () -> service.checkout(customer, KEY, card));
    assertThat(jdbc.queryForObject("select count(*) from commerce_payment", Integer.class))
        .isZero();
    when(payments.cardInputAvailable("pk_test_fixture")).thenReturn(true);
    org.springframework.test.util.ReflectionTestUtils.setField(
        service, "publishableKey", "pk_test_fixture");
    var accepted = service.checkout(customer, KEY, card);
    var draining = restart(CLOCK);
    org.springframework.test.util.ReflectionTestUtils.setField(draining, "checkoutEnabled", false);
    org.springframework.test.util.ReflectionTestUtils.setField(draining, "demo", false);
    assertThat(draining.checkout(customer, KEY, card)).isEqualTo(accepted);
    error("SERVICE_UNAVAILABLE", () -> draining.quote(customer, SECOND, request));
    verify(payments, times(1)).capture(any(), eq("ctoken_fixture"));
    assertThat(jdbc.queryForObject("select count(*) from commerce_payment", Integer.class))
        .isEqualTo(1);
  }

  @Test
  void discountedQuoteEndsWithTheMembershipAndKeepsItsTermsOnReplay() {
    // Issued at 14:55 for a membership ending at 15:00: the 10-minute quote must not reach 15:05.
    var membershipEnd = NOW.plusSeconds(300);
    when(premium.validUntil(customer)).thenReturn(membershipEnd);

    var price = service.quote(customer, KEY, request);
    assertThat(price.expiresAt()).isEqualTo(membershipEnd);

    when(premium.validUntil(customer)).thenReturn(NOW.plusSeconds(7200));
    assertThat(service.quote(customer, KEY, request)).isEqualTo(price);

    error(
        "QUOTE_EXPIRED",
        () ->
            restart(Clock.fixed(membershipEnd, ZoneOffset.UTC))
                .checkout(customer, KEY, charge(price)));
    verifyNoInteractions(payments);
  }

  private Offer discounted(String id) {
    return new Offer(
        "Demo hotel",
        "Twin",
        new OwnerTerms(
            "owner-quote",
            new OwnerPrice(Currency.getInstance("USD"), 9000, 1000),
            NOW.plusSeconds(600)),
        id);
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void ownerDiscountIsStoredEvenIfBrowserOmitsItAndSurvivesRestart(boolean sendId) {
    when(premium.validUntil(customer)).thenReturn(NOW.plusSeconds(7200));
    when(provider.quote(any())).thenReturn(discounted("dsc-102938"));
    String supplied = sendId ? "dsc-102938" : null;

    var price = service.quote(customer, KEY, new QuoteRequest(stay, supplied, null, false));
    assertThat(price.discountAmountMinor()).isEqualTo(1000);
    assertThat(jdbc.queryForObject("select discount_id from commerce_quote", String.class))
        .isEqualTo("dsc-102938");

    var restarted = restart(CLOCK);
    var result =
        restarted.checkout(
            customer, KEY, new CheckoutRequest(stay, supplied, price.quoteId(), "demo_success"));
    verify(payments).capture(result.paymentId(), "demo_success");
  }

  @Test
  void customerProvidedDiscountMustMatchOwnerBeforeQuoteAndBeforeCapture() {
    when(premium.validUntil(customer)).thenReturn(NOW.plusSeconds(7200));
    when(provider.quote(any())).thenReturn(discounted("dsc-102938"));
    error(
        "PRICE_CHANGED",
        () -> service.quote(customer, KEY, new QuoteRequest(stay, "dsc-wrong", null, false)));
    assertThat(jdbc.queryForObject("select count(*) from commerce_quote", Integer.class)).isZero();
    var price = service.quote(customer, KEY, request);
    error(
        "PRICE_CHANGED",
        () ->
            service.checkout(
                customer,
                KEY,
                new CheckoutRequest(stay, "dsc-wrong", price.quoteId(), "demo_success")));
    assertNoCapture();
    verify(provider, times(2)).quote(any());
  }

  @Test
  void ownerChangesDiscountIdentityAtSamePriceOrOmitsItAndNoCaptureStarts() {
    when(premium.validUntil(customer)).thenReturn(NOW.plusSeconds(7200));
    when(provider.quote(any())).thenReturn(discounted("dsc-102938"));
    var price = service.quote(customer, KEY, request);
    for (String changed : new String[] {"dsc-102939", null}) {
      when(provider.quote(any())).thenReturn(discounted(changed));
      error("PRICE_CHANGED", () -> restart(CLOCK).checkout(customer, KEY, charge(price)));
      assertNoCapture();
    }
  }

  @Test
  void standardFirstQuoteAndRefreshRejectPremiumDiscountsEvenWithoutABrowserDiscountId() {
    var unexpected = new Offer("Demo hotel", "Twin", OFFER.terms(), "dsc-102938");
    for (Offer invalid : List.of(unexpected, discounted(null))) {
      when(provider.quote(any())).thenReturn(invalid);
      error("PRICE_CHANGED", () -> service.quote(customer, KEY, request));
    }
    assertThat(jdbc.queryForObject("select count(*) from commerce_quote", Integer.class)).isZero();

    when(premium.validUntil(customer)).thenReturn(NOW.plusSeconds(7200));
    when(provider.quote(any())).thenReturn(discounted("dsc-102938"));
    var oldPremiumQuote = service.quote(customer, KEY, request);
    when(premium.validUntil(customer)).thenReturn(null);
    error(
        "PRICE_CHANGED",
        () ->
            service.quote(
                customer, SECOND, new QuoteRequest(stay, null, oldPremiumQuote.quoteId(), false)));
    assertThat(jdbc.queryForObject("select count(*) from commerce_quote", Integer.class)).isOne();
    assertNoCapture();
  }

  @Test
  void standardQuoteBindsNullAndRejectsAnUnexpectedOwnerDiscountAtSamePrice() {
    var price = service.quote(customer, KEY, request);
    assertThat(jdbc.queryForObject("select discount_id from commerce_quote", String.class))
        .isNull();
    when(provider.quote(any()))
        .thenReturn(new Offer("Demo hotel", "Twin", OFFER.terms(), "dsc-102938"));
    error("PRICE_CHANGED", () -> service.checkout(customer, KEY, charge(price)));
    assertNoCapture();
    when(provider.quote(any())).thenReturn(OFFER);
    var result = service.checkout(customer, KEY, charge(price));
    verify(payments).capture(result.paymentId(), "demo_success");
  }

  @Test
  void refreshedQuoteBindsNewDiscountButOnlyNewHandleCanBePaidBeforeMembershipExpiry() {
    var until = NOW.plusSeconds(300);
    when(premium.validUntil(customer)).thenReturn(until);
    when(provider.quote(any())).thenReturn(discounted("dsc-102938"));
    var initial = service.quote(customer, KEY, request);
    when(provider.quote(any())).thenReturn(discounted("dsc-102939"));
    var replacement =
        service.quote(customer, SECOND, new QuoteRequest(stay, null, initial.quoteId(), false));
    assertThat(replacement.expiresAt()).isEqualTo(until);
    assertThat(jdbc.queryForList("select discount_id from commerce_quote", String.class))
        .containsExactlyInAnyOrder("dsc-102938", "dsc-102939");
    error("PRICE_CHANGED", () -> service.checkout(customer, KEY, charge(initial)));
    error(
        "QUOTE_EXPIRED",
        () ->
            restart(Clock.fixed(until, ZoneOffset.UTC))
                .checkout(customer, KEY, charge(replacement)));
    assertNoCapture();
    var result = service.checkout(customer, KEY, charge(replacement));
    verify(payments).capture(result.paymentId(), "demo_success");
  }

  private void assertNoCapture() {
    assertThat(jdbc.queryForObject("select count(*) from commerce_payment", Integer.class))
        .isZero();
    verifyNoInteractions(payments);
  }

  @Test
  void quoteWithoutMembershipKeepsTheNormalExpiry() {
    assertThat(service.quote(customer, KEY, request).expiresAt()).isEqualTo(NOW.plusSeconds(600));
  }

  @Test
  void staleMembershipPriceOrOwnerOutageCannotStartPayment() {
    when(premium.validUntil(customer)).thenReturn(NOW.plusSeconds(7200));
    Price price = service.quote(customer, KEY, request);
    when(premium.validUntil(customer)).thenReturn(null);
    error("PRICE_CHANGED", () -> service.checkout(customer, KEY, charge(price)));
    var replacement =
        service.quote(customer, SECOND, new QuoteRequest(stay, null, price.quoteId(), true));
    when(provider.quote(argThat(ask -> ask != null && ask.accepted() != null)))
        .thenReturn(offer("Twin", "USD", 12000))
        .thenThrow(new CommerceError(503, "SERVICE_UNAVAILABLE", "owner outage"));
    error("PRICE_CHANGED", () -> service.checkout(customer, KEY, charge(replacement)));
    error("SERVICE_UNAVAILABLE", () -> service.checkout(customer, KEY, charge(replacement)));
    assertThat(jdbc.queryForObject("select count(*) from commerce_payment", Integer.class))
        .isZero();
    verifyNoInteractions(payments);
  }

  @Test
  void refreshingASupersededReplayStaysOnTheSameUnpaidIntent() {
    var first = service.quote(customer, KEY, request);
    var refresh = new QuoteRequest(stay, null, first.quoteId(), false);
    var lost = service.quote(customer, SECOND, refresh);
    var latest =
        service.quote(
            customer, "second-tab-refresh", new QuoteRequest(stay, null, lost.quoteId(), true));
    assertThat(service.quote(customer, SECOND, refresh)).isEqualTo(lost);
    var next =
        service.quote(
            customer, "recover-first-tab", new QuoteRequest(stay, null, lost.quoteId(), false));
    assertThat(next.amountMinor()).isEqualTo(latest.amountMinor());
    assertThat(jdbc.queryForObject("select count(*) from commerce_intent", Integer.class)).isOne();
    error("PRICE_CHANGED", () -> service.checkout(customer, KEY, charge(lost)));
    var order = service.checkout(customer, SECOND, charge(next));
    assertThat(service.recover(customer, latest.quoteId())).isEqualTo(order);
    assertThat(service.recoverBooking(customer, lost.quoteId()).bookingId())
        .isEqualTo(order.bookingId());
    error("QUOTE_NOT_FOUND", () -> service.recoverBooking(Ids.next(), lost.quoteId()));
    error("CHECKOUT_IN_PROGRESS", () -> service.quote(customer, "blocked-old-refresh", refresh));
    verify(payments).capture(order.paymentId(), "demo_success");
  }

  @Test
  void restartReleasesOnlyExpiredClaimsThatNeverReachedTheProcessor() {
    var quote = service.quote(customer, KEY, request);
    doThrow(new IllegalStateException("restart before send"))
        .when(payments)
        .capture(any(), anyString());
    assertThatThrownBy(() -> service.checkout(customer, KEY, charge(quote)))
        .isInstanceOf(IllegalStateException.class);
    var original = service.recover(customer, quote.quoteId());
    restart(Clock.fixed(quote.expiresAt().minusMillis(1), ZoneOffset.UTC)).expireUnsent();
    assertThat(service.recover(customer, quote.quoteId())).isEqualTo(original);
    var restarted = restart(Clock.fixed(quote.expiresAt(), ZoneOffset.UTC));
    restarted.expireUnsent();
    restarted.expireUnsent();
    error("QUOTE_EXPIRED", () -> restarted.checkout(customer, KEY, charge(quote)));
    error("QUOTE_EXPIRED", () -> restarted.recover(customer, quote.quoteId()));
    var replacement =
        restarted.quote(customer, SECOND, new QuoteRequest(stay, null, quote.quoteId(), false));
    assertThat(replacement.quoteId()).isNotEqualTo(quote.quoteId());
    verify(payments).capture(original.paymentId(), "demo_success");
    assertThat(jdbc.queryForObject("select count(*) from commerce_outbox", Integer.class)).isZero();
  }

  @Test
  void restartAndReplayRecoverWithoutOwnerOrNewCharge() {
    Price price = service.quote(customer, KEY, request);
    Result original = service.checkout(customer, KEY, charge(price));
    assertThat(original.status()).isEqualTo("RECONCILING_PAYMENT");
    assertThat(original.paymentStatus()).isEqualTo("PROCESSING");
    var restarted = restart(Clock.offset(CLOCK, Duration.ofDays(3)));
    jdbc.update("update commerce_payment set capture_started_at=?", java.sql.Timestamp.from(NOW));
    restarted.expireUnsent();
    reset(provider);
    assertThat(restarted.checkout(customer, KEY, charge(price))).isEqualTo(original);
    assertThat(restarted.checkout(customer, SECOND, charge(price))).isEqualTo(original);
    assertThat(restarted.recover(customer, price.quoteId())).isEqualTo(original);
    error(
        "IDEMPOTENCY_CONFLICT",
        () ->
            restarted.checkout(
                customer, KEY, new CheckoutRequest(stay, null, price.quoteId(), "demo_other")));
    error("NOT_FOUND", () -> restarted.detail(Ids.next(), original.bookingId()));
    assertThat(restarted.list(customer, "PENDING_AND_ACTIVE", null, 5).items()).isEmpty();
    jdbc.update("update commerce_payment set status='CAPTURED'");
    jdbc.update("update commerce_booking set status='CONFIRMED',provider_booking_id=?", Ids.next());
    assertThat(restarted.checkout(customer, UUID.randomUUID().toString(), charge(price)).status())
        .isEqualTo("AWAITING_PROVIDER");
    assertThat(restarted.detail(customer, original.bookingId()).status()).isEqualTo("CONFIRMED");
    verifyNoInteractions(provider);
    verify(payments).capture(original.paymentId(), "demo_success");
  }

  @Test
  void pausedGatewayKeepsOneOrderAcrossKeysAndRefreshAndDispatchesOnceAfterCapture()
      throws Exception {
    // #96: real payment service; only the gateway and the outbox are doubles.
    var gateway = mock(PaymentPort.class);
    var outbox = mock(CommerceOutbox.class);
    when(gateway.account()).thenReturn("platform");
    var real = new BookingPaymentService(jdbc, tx, gateway, outbox, CLOCK);
    var checkout =
        new BookingCheckoutService(
            new CommerceRepository(jdbc), provider, premium, real, tx, CLOCK);
    var initial = checkout.quote(customer, KEY, request);
    var accepted =
        checkout.quote(customer, SECOND, new QuoteRequest(stay, null, initial.quoteId(), false));
    var entered = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    when(gateway.capture(any(), eq("demo_success"), anyString(), anyLong()))
        .thenAnswer(
            call -> {
              entered.countDown();
              if (!release.await(15, TimeUnit.SECONDS))
                throw new AssertionError("Gateway was not released");
              return new PaymentPort.Result(
                  "SUCCESS",
                  "pi_once",
                  "platform",
                  call.getArgument(2),
                  call.<Long>getArgument(3),
                  NOW.minusSeconds(1));
            });

    Result inFlight;
    try (var pool = Executors.newFixedThreadPool(2)) {
      var first = pool.submit(() -> checkout.checkout(customer, KEY, charge(accepted)));
      try {
        assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
        var otherBrowser =
            pool.submit(() -> checkout.checkout(customer, "other-browser-key-1", charge(initial)));
        error(
            "CHECKOUT_IN_PROGRESS",
            () ->
                checkout.quote(
                    customer,
                    "refresh-while-paused",
                    new QuoteRequest(stay, null, accepted.quoteId(), false)));
        inFlight = otherBrowser.get(5, TimeUnit.SECONDS);
        assertThat(inFlight.paymentStatus()).isEqualTo("PROCESSING");
        assertThat(jdbc.queryForObject("select count(*) from commerce_quote", Integer.class))
            .isEqualTo(2);
        verifyNoInteractions(outbox);
      } finally {
        release.countDown();
      }
      var settled = first.get(5, TimeUnit.SECONDS);
      assertThat(settled.bookingId()).isEqualTo(inFlight.bookingId());
      assertThat(settled.paymentId()).isEqualTo(inFlight.paymentId());
    }
    var afterCapture = checkout.checkout(customer, "after-capture-key-1", charge(initial));
    assertThat(afterCapture.bookingId()).isEqualTo(inFlight.bookingId());
    assertThat(afterCapture.paymentId()).isEqualTo(inFlight.paymentId());
    verify(gateway, times(1)).capture(any(), anyString(), anyString(), anyLong());
    verify(outbox, times(1))
        .enqueue(eq("BOOKING_CREATE"), eq(inFlight.bookingId()), anyString(), anyString());
  }

  @Test
  void committedClaimIsVisibleToRetriesBeforeTheProcessorReturns() throws Exception {
    var initial = service.quote(customer, KEY, request);
    var accepted =
        service.quote(customer, SECOND, new QuoteRequest(stay, null, initial.quoteId(), false));
    var entered = new CountDownLatch(1);
    var finish = new CountDownLatch(1);
    doAnswer(
            call -> {
              entered.countDown();
              if (!finish.await(15, TimeUnit.SECONDS))
                throw new AssertionError("Processor was not released");
              return null;
            })
        .when(payments)
        .capture(any(), anyString());

    Result recovered;
    try (var executor = Executors.newSingleThreadExecutor()) {
      var submitted = executor.submit(() -> service.checkout(customer, KEY, charge(accepted)));
      try {
        assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
        var reconnect = restart(Clock.fixed(accepted.expiresAt(), ZoneOffset.UTC));
        recovered = reconnect.checkout(customer, KEY, charge(accepted));
        assertThat(recovered.paymentStatus()).isEqualTo("PROCESSING");
        assertThat(reconnect.checkout(customer, SECOND, charge(initial))).isEqualTo(recovered);
        assertThat(reconnect.recover(customer, accepted.quoteId())).isEqualTo(recovered);
        error("IDEMPOTENCY_CONFLICT", () -> reconnect.checkout(customer, SECOND, charge(accepted)));
        error(
            "CHECKOUT_IN_PROGRESS",
            () ->
                reconnect.quote(
                    customer,
                    "refresh-while-processing",
                    new QuoteRequest(stay, null, accepted.quoteId(), false)));
        assertThat(jdbc.queryForObject("select count(*) from commerce_payment", Integer.class))
            .isOne();
        assertThat(jdbc.queryForObject("select count(*) from commerce_outbox", Integer.class))
            .isZero();
      } finally {
        finish.countDown();
      }
      assertThat(submitted.get(5, TimeUnit.SECONDS)).isEqualTo(recovered);
    }
    verify(payments).capture(recovered.paymentId(), "demo_success");
    verify(provider, times(3)).quote(any());
  }

  @Test
  void seoulStayExpiresAtTheLocalMidnightAndDoesNotCapture() {
    var seoul =
        new Stay(
            stay.providerId(),
            stay.roomId(),
            "KR-SEL",
            stay.checkInDate(),
            stay.checkOutDate(),
            1,
            1,
            0);
    var beforeMidnight =
        restart(Clock.fixed(Instant.parse("2027-01-15T14:59:59Z"), ZoneOffset.UTC));
    when(provider.quote(argThat(ask -> ask != null && ask.stay().equals(seoul))))
        .thenReturn(
            new Offer(
                "Demo hotel",
                "Double",
                new OwnerTerms(
                    "owner-quote",
                    new OwnerPrice(Currency.getInstance("KRW"), 165000, 0),
                    Instant.parse("2027-01-15T15:09:59Z")),
                null));
    var quote = beforeMidnight.quote(customer, KEY, new QuoteRequest(seoul, null, null, false));
    assertThat(quote.currency()).isEqualTo("KRW");
    assertThat(quote.amountMinor()).isEqualTo(165000);
    var midnight = restart(Clock.fixed(Instant.parse("2027-01-15T15:00:00Z"), ZoneOffset.UTC));
    error(
        "VALIDATION_FAILED",
        () ->
            midnight.checkout(
                customer,
                SECOND,
                new CheckoutRequest(seoul, null, quote.quoteId(), "demo_success")));
    verifyNoInteractions(payments);
  }

  @Test
  void declineReplayHasNoSecondSideEffectAndNewMethodCanRetry() {
    var price = service.quote(customer, KEY, request);
    doAnswer(
            invocation -> {
              jdbc.update(
                  "update commerce_payment set status='FAILED',decline_reason='CARD_EXPIRED' where id=?",
                  invocation.<UUID>getArgument(0));
              jdbc.update("update commerce_booking set status='REJECTED'");
              throw new CommerceError(402, "PAYMENT_DECLINED", "Declined");
            })
        .doNothing()
        .when(payments)
        .capture(any(), anyString());
    error("PAYMENT_DECLINED", () -> service.checkout(customer, KEY, charge(price)));
    var failed = service.recoverBooking(customer, price.quoteId());
    assertThat(failed.paymentStatus()).isEqualTo("FAILED");
    assertThat(service.recoverBooking(customer, price.quoteId())).isEqualTo(failed);
    verify(payments).capture(any(), anyString());
    // The replay repeats the stored reason and wording; it never calls the processor again.
    assertThatThrownBy(() -> service.checkout(customer, KEY, charge(price)))
        .isInstanceOfSatisfying(
            CommerceError.class,
            e -> {
              assertThat(e.reason()).isEqualTo(DeclineReason.CARD_EXPIRED);
              assertThat(e.getMessage()).isEqualTo("Your card has expired. Use another card.");
            });
    service.checkout(
        customer, SECOND, new CheckoutRequest(stay, null, price.quoteId(), "demo_retry"));
    verify(payments, times(2)).capture(any(), anyString());
  }

  @Test
  void pagesAreOwnedAndCursorScoped() {
    for (String key : List.of(KEY, SECOND)) {
      var price = service.quote(customer, key, request);
      service.checkout(customer, key, charge(price));
    }
    jdbc.update("update commerce_payment set status='CAPTURED'");
    jdbc.update("update commerce_booking set status='CONFIRMED'");
    var first = service.list(customer, "PENDING_AND_ACTIVE", null, 1);
    var second = service.list(customer, "PENDING_AND_ACTIVE", first.nextCursor(), 1);
    assertThat(first.items()).hasSize(1);
    assertThat(second.items()).hasSize(1).doesNotContainAnyElementsOf(first.items());
    assertThat(second.nextCursor()).isNull();
    error(
        "VALIDATION_FAILED",
        () -> service.list(Ids.next(), "PENDING_AND_ACTIVE", first.nextCursor(), 1));
    error("VALIDATION_FAILED", () -> service.list(customer, "PENDING_AND_ACTIVE", "bad", 1));
    error("VALIDATION_FAILED", () -> service.list(customer, "UNKNOWN", null, 1));
    error("VALIDATION_FAILED", () -> service.list(customer, "NOT_REVIEWED", null, 51));
    var later = restart(Clock.offset(CLOCK, Duration.ofDays(70)));
    assertThat(later.list(customer, "NOT_REVIEWED", null, 10).items()).hasSize(2);
    jdbc.update("update commerce_booking set review_id=?", Ids.next());
    assertThat(later.list(customer, "PAST", null, 10).items()).hasSize(2);
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void whicheverOfRefreshAndCaptureCommitsWhileTheOwnerIsSlowWins(boolean refreshIsSlow)
      throws Exception {
    Price initial = service.quote(customer, KEY, request);
    var waiting = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    when(provider.quote(any()))
        .thenAnswer(
            i -> {
              waiting.countDown();
              if (!release.await(10, TimeUnit.SECONDS)) throw new AssertionError("Not released");
              return OFFER;
            })
        .thenReturn(OFFER);
    Callable<Price> refresh =
        () ->
            service.quote(customer, SECOND, new QuoteRequest(stay, null, initial.quoteId(), false));
    Callable<Result> checkout = () -> service.checkout(customer, KEY, charge(initial));
    try (var pool = Executors.newFixedThreadPool(2)) {
      Future<?> slow = refreshIsSlow ? pool.submit(refresh) : pool.submit(checkout);
      assertThat(waiting.await(5, TimeUnit.SECONDS)).isTrue();
      Future<?> quick = refreshIsSlow ? pool.submit(checkout) : pool.submit(refresh);
      try {
        // Nothing is locked while the owner thinks, so the other request finishes.
        quick.get(5, TimeUnit.SECONDS);
      } finally {
        release.countDown();
      }
      assertThatThrownBy(() -> slow.get(5, TimeUnit.SECONDS))
          .isInstanceOfSatisfying(
              ExecutionException.class,
              e ->
                  assertThat(((CommerceError) e.getCause()).code())
                      .isEqualTo(refreshIsSlow ? "CHECKOUT_IN_PROGRESS" : "PRICE_CHANGED"));
    }
    assertThat(jdbc.queryForObject("select count(*) from commerce_payment", Integer.class))
        .isEqualTo(refreshIsSlow ? 1 : 0);
    assertThat(jdbc.queryForObject("select count(*) from commerce_quote", Integer.class))
        .isEqualTo(refreshIsSlow ? 1 : 2);
    verify(payments, times(refreshIsSlow ? 1 : 0)).capture(any(), anyString());
  }

  @Test
  void anUnchangedOwnerExpiryFinerThanTheDatabaseKeepsStillConfirms() {
    var terms = OFFER.terms();
    var nanos =
        new OwnerTerms(terms.ownerQuoteId(), terms.price(), terms.expiresAt().plusNanos(123456789));
    when(provider.quote(any())).thenReturn(new Offer("Hotel", "Twin", nanos, null));

    var price = service.quote(customer, KEY, request);

    assertThat(service.checkout(customer, KEY, charge(price)).bookingId()).isNotNull();
  }

  @Test
  void anOwnerExpiryBroughtForwardStopsTheCharge() {
    var price = service.quote(customer, KEY, request);
    var terms = OFFER.terms();
    var sooner =
        new OwnerTerms(terms.ownerQuoteId(), terms.price(), price.expiresAt().minusSeconds(1));
    when(provider.quote(argThat(ask -> ask != null && ask.accepted() != null)))
        .thenReturn(new Offer("Hotel", "Twin", sooner, null));

    error("PRICE_CHANGED", () -> service.checkout(customer, KEY, charge(price)));
    verifyNoInteractions(payments);
  }

  @Test
  void theOrderKeepsOneIdFromItsFirstQuoteAndConfirmsTheSameTerms() {
    var price = service.quote(customer, KEY, request);
    var order = service.checkout(customer, KEY, charge(price));

    var asks = org.mockito.ArgumentCaptor.forClass(OwnerQuotes.Ask.class);
    verify(provider, times(2)).quote(asks.capture());
    var first = asks.getAllValues().getFirst();
    var confirmation = asks.getAllValues().getLast();
    assertThat(first.accepted()).isNull();
    assertThat(confirmation.accepted().ownerQuoteId()).isEqualTo("owner-quote");
    assertThat(order.bookingId()).isEqualTo(first.orderId()).isEqualTo(confirmation.orderId());
  }

  @Test
  void aDifferentOwnerQuoteAtCheckoutIsNotCharged() {
    var price = service.quote(customer, KEY, request);
    var other = new OwnerTerms("another-quote", OFFER.terms().price(), OFFER.terms().expiresAt());
    when(provider.quote(any())).thenReturn(new Offer(null, null, other, null));

    error("PRICE_CHANGED", () -> service.checkout(customer, KEY, charge(price)));
    verifyNoInteractions(payments);
  }

  @Test
  void browserBodyIsValidatedWithoutImplicitCoercion() {
    var demo = new MockEnvironment();
    demo.setActiveProfiles("commerce-demo");
    var controller = new BookingController(service, demo);
    var body =
        new HashMap<String, Object>(
            Map.of(
                "providerId",
                stay.providerId().toString(),
                "roomId",
                stay.roomId().toString(),
                "cityCode",
                stay.cityCode(),
                "checkInDate",
                stay.checkInDate().toString(),
                "checkOutDate",
                stay.checkOutDate().toString(),
                "roomQuantity",
                1,
                "adults",
                2,
                "children",
                0));
    body.put("amountMinor", 1);
    error("VALIDATION_FAILED", () -> controller.quote(customer, KEY, body, false));
    body.remove("amountMinor");
    body.put("providerId", "not-a-uuid");
    error("VALIDATION_FAILED", () -> controller.quote(customer, KEY, body, false));
    body.put("providerId", stay.providerId().toString());
    for (Object value : List.of(0, 3, 1.5, "1")) {
      body.put("roomQuantity", value);
      error("VALIDATION_FAILED", () -> controller.quote(customer, KEY, body, false));
    }
    body.put("roomQuantity", 1);
    Price price = controller.quote(customer, KEY, body, false);
    body.put("refreshOf", price.quoteId().toString());
    var replacement = controller.quote(customer, SECOND, body, true);
    body.remove("refreshOf");
    body.put("acceptedQuoteId", replacement.quoteId().toString());
    error("VALIDATION_FAILED", () -> controller.checkout(customer, KEY, body));
    body.put("paymentMethodToken", "demo_success");
    var result = controller.checkout(customer, KEY, body);
    assertThat(controller.detail(customer, result.bookingId()).paymentId())
        .isEqualTo(result.paymentId());
    assertThat(service.recover(customer, price.quoteId())).isEqualTo(result);
    assertThat(controller.list(customer, "PENDING_AND_ACTIVE", null, 10).items()).isEmpty();
  }
}
