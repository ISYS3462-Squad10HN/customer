package io.roomscanner.customer.commerce.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.roomscanner.customer.commerce.CommerceDatabaseTest;
import io.roomscanner.customer.commerce.CommerceError;
import io.roomscanner.customer.commerce.Ids;
import io.roomscanner.customer.commerce.adapters.out.CommerceRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * #90: concurrent checkout and duplicate, stale or mismatched provider events never wrong-account
 * activate, never give a second year, and never revive a declined purchase. Premium has no
 * cancellation path, so there is no purchase-versus-cancel race to test.
 */
class PremiumRacesTest extends CommerceDatabaseTest {
  private static final String RETURN = "/account/premium";
  private final Instant now = Instant.parse("2026-12-16T00:00:00Z");
  private final Clock clock = Clock.fixed(now, ZoneOffset.UTC);
  private final UUID customer = Ids.next();
  private final DemoPaymentProcessor port = mock(DemoPaymentProcessor.class);
  private final CommerceOutbox outbox = mock(CommerceOutbox.class);
  private PremiumMembershipService premium;
  private BookingPaymentService payments;

  @BeforeEach
  void fixture() {
    when(port.account()).thenReturn("platform");
    when(port.acceptsCardTokens()).thenReturn(true);
    payments = new BookingPaymentService(jdbc, tx, port, outbox, clock);
    premium =
        new PremiumMembershipService(
            jdbc,
            tx,
            new CommerceRepository(jdbc),
            outbox,
            clock,
            new PremiumCheckoutDestination("https://portal.example", false),
            payments,
            "pk_test_fixture");
  }

  private PaymentPort.Result paid(String reference) {
    return new PaymentPort.Result("SUCCESS", reference, "platform", "USD", 10000, now);
  }

  private <T> List<T> concurrently(List<Callable<T>> work) throws Exception {
    var pool = Executors.newFixedThreadPool(work.size());
    var gate = new CountDownLatch(1);
    try {
      var futures = new ArrayList<Future<T>>();
      for (var job : work) {
        futures.add(
            pool.submit(
                () -> {
                  gate.await();
                  return job.call();
                }));
      }
      gate.countDown();
      var results = new ArrayList<T>();
      for (var future : futures) results.add(future.get());
      return results;
    } finally {
      pool.shutdownNow();
    }
  }

  private int purchases(String statuses) {
    return jdbc.queryForObject(
        "select count(*) from commerce_payment where purpose='PREMIUM' and status in ("
            + statuses
            + ")",
        Integer.class);
  }

  @Test
  void noOriginRefusesBeforeCreatingAPremiumPayment() {
    var unavailable =
        new PremiumMembershipService(
            jdbc,
            tx,
            new CommerceRepository(jdbc),
            outbox,
            clock,
            new PremiumCheckoutDestination("", false),
            payments,
            "pk_test_fixture");
    assertThatThrownBy(() -> unavailable.checkout(customer, "closed-key-0000000000", RETURN))
        .isInstanceOfSatisfying(
            CommerceError.class, error -> assertThat(error.status()).isEqualTo(503));
    assertThat(
            jdbc.queryForObject(
                "select count(*) from commerce_payment where customer_id=?",
                Integer.class,
                customer))
        .isZero();
  }

  @Test
  void unavailableNormalCardInputLeavesNoUnpaidPaymentOrReservedKey() {
    when(port.acceptsCardTokens()).thenReturn(false);
    String attempt = "closed-card-key-000000";
    assertThatThrownBy(() -> premium.checkout(customer, attempt, RETURN))
        .isInstanceOfSatisfying(
            CommerceError.class, error -> assertThat(error.code()).isEqualTo("CARD_PAYMENTS_OFF"));
    assertThat(purchases("'REQUIRES_ACTION'")).isZero();
    assertThat(
            jdbc.queryForObject(
                "select count(*) from commerce_booking_request where customer_id=? and operation='PREMIUM'",
                Integer.class,
                customer))
        .isZero();
    verifyNoInteractions(outbox);

    when(port.acceptsCardTokens()).thenReturn(true);
    var accepted = premium.checkout(customer, attempt, RETURN);
    when(port.acceptsCardTokens()).thenReturn(false);
    assertThat(premium.checkout(customer, attempt, RETURN)).isEqualTo(accepted);
    assertThatThrownBy(() -> premium.checkout(customer, "other-closed-key-00000", RETURN))
        .isInstanceOfSatisfying(
            CommerceError.class, error -> assertThat(error.code()).isEqualTo("CARD_PAYMENTS_OFF"));
    assertThat(purchases("'REQUIRES_ACTION'")).isOne();
    assertThat(
            jdbc.queryForObject(
                "select count(*) from commerce_booking_request where customer_id=? and operation='PREMIUM'",
                Integer.class,
                customer))
        .isOne();
    verifyNoInteractions(outbox);
  }

  @Test
  void absentOrNonSandboxKeyCannotReserveANormalPremiumPayment() {
    for (String key : new String[] {"", "pk_test_", "pk_live_fixture", "pk_test_bad key"}) {
      var unavailable =
          new PremiumMembershipService(
              jdbc,
              tx,
              new CommerceRepository(jdbc),
              outbox,
              clock,
              new PremiumCheckoutDestination("https://portal.example", false),
              payments,
              key);
      assertThatThrownBy(() -> unavailable.checkout(customer, "no-sandbox-key-00000", RETURN))
          .isInstanceOfSatisfying(
              CommerceError.class,
              error -> assertThat(error.code()).isEqualTo("CARD_PAYMENTS_OFF"));
    }
    assertThat(purchases("'REQUIRES_ACTION'")).isZero();
    assertThat(
            jdbc.queryForObject(
                "select count(*) from commerce_booking_request where customer_id=? and operation='PREMIUM'",
                Integer.class,
                customer))
        .isZero();
    verifyNoInteractions(outbox);
  }

  @Test
  void manyTabsCheckingOutAtOnceShareOneUnpaidPurchase() throws Exception {
    var work = new ArrayList<Callable<UUID>>();
    for (int i = 0; i < 5; i++) {
      var key = "tab-key-" + "0".repeat(10) + i;
      work.add(() -> premium.checkout(customer, key, RETURN).paymentId());
    }

    assertThat(Set.copyOf(concurrently(work))).hasSize(1);
    assertThat(purchases("'REQUIRES_ACTION'")).isOne();
  }

  @Test
  void duplicateSignedEventsDeliveredAtOnceGiveOneYearOnce() throws Exception {
    var id = premium.checkout(customer, "first-key-0000000000", RETURN).paymentId();
    var work = new ArrayList<Callable<Boolean>>();
    for (int i = 0; i < 4; i++)
      work.add(
          () -> {
            payments.confirmSignedWebhook(id, paid("pi_year"));
            return true;
          });

    concurrently(work);

    verify(outbox, times(1))
        .enqueue(eq("MEMBERSHIP_ACTIVATED"), eq(customer), anyString(), anyString());
    assertThat(premium.validUntil(customer)).isEqualTo(Instant.parse("2027-12-16T00:00:00Z"));
    assertThat(purchases("'CAPTURED'")).isOne();
  }

  @Test
  void checkoutRacingActivationNeverCreatesASecondPurchaseOrYear() throws Exception {
    var id = premium.checkout(customer, "first-key-0000000000", RETURN).paymentId();
    var work =
        List.<Callable<Object>>of(
            () -> {
              payments.confirmSignedWebhook(id, paid("pi_year"));
              return null;
            },
            () -> {
              try {
                return premium.checkout(customer, "second-key-000000000", RETURN).paymentId();
              } catch (CommerceError active) {
                return active.code();
              }
            });

    var results = concurrently(work);

    assertThat(results.get(1)).isIn(id, "MEMBERSHIP_ACTIVE");
    assertThat(purchases("'REQUIRES_ACTION','PROCESSING','CAPTURED'")).isOne();
    assertThat(premium.validUntil(customer)).isEqualTo(Instant.parse("2027-12-16T00:00:00Z"));
    verify(outbox, times(1))
        .enqueue(eq("MEMBERSHIP_ACTIVATED"), eq(customer), anyString(), anyString());
  }

  @Test
  void aStaleDeclineAfterVerifiedSuccessChangesNothing() {
    var id = premium.checkout(customer, "first-key-0000000000", RETURN).paymentId();
    payments.confirmSignedWebhook(id, paid("pi_year"));

    payments.confirmSignedWebhook(
        id, new PaymentPort.Result("DECLINED", "pi_year", "platform", "USD", 10000));

    assertThat(premium.active(customer)).isTrue();
    assertThat(purchases("'CAPTURED'")).isOne();
  }

  @Test
  void aLateSuccessForADeclinedPurchaseCannotReviveItAndTheRetryActivates() {
    var first = premium.checkout(customer, "first-key-0000000000", RETURN).paymentId();
    payments.confirmSignedWebhook(
        first, new PaymentPort.Result("DECLINED", "pi_declined", "platform", "USD", 10000));
    var retry = premium.checkout(customer, "second-key-000000000", RETURN).paymentId();
    assertThat(retry).isNotEqualTo(first);

    payments.confirmSignedWebhook(first, paid("pi_declined"));

    assertThat(premium.active(customer)).isFalse();
    verifyNoInteractions(outbox);
    payments.confirmSignedWebhook(retry, paid("pi_retry"));
    assertThat(premium.active(customer)).isTrue();
    verify(outbox, times(1))
        .enqueue(eq("MEMBERSHIP_ACTIVATED"), eq(customer), anyString(), anyString());
  }

  @Test
  void aSecondSuccessWithAnotherReferenceCannotAddAYear() {
    var id = premium.checkout(customer, "first-key-0000000000", RETURN).paymentId();
    payments.confirmSignedWebhook(id, paid("pi_year"));
    var later = Instant.parse("2026-12-20T00:00:00Z");

    assertThatThrownBy(
            () ->
                payments.confirmSignedWebhook(
                    id,
                    new PaymentPort.Result("SUCCESS", "pi_other", "platform", "USD", 10000, later)))
        .isInstanceOfSatisfying(CommerceError.class, e -> assertThat(e.status()).isEqualTo(409));

    assertThat(premium.validUntil(customer)).isEqualTo(Instant.parse("2027-12-16T00:00:00Z"));
  }

  @Test
  void eventsForTheWrongAmountAccountOrCurrencyNeverActivate() {
    var id = premium.checkout(customer, "first-key-0000000000", RETURN).paymentId();

    for (var wrong :
        List.of(
            new PaymentPort.Result("SUCCESS", "pi_a", "platform", "USD", 9999, now),
            new PaymentPort.Result("SUCCESS", "pi_a", "other-account", "USD", 10000, now),
            new PaymentPort.Result("SUCCESS", "pi_a", "platform", "KRW", 10000, now),
            new PaymentPort.Result("SUCCESS", " ", "platform", "USD", 10000, now))) {
      assertThatThrownBy(() -> payments.confirmSignedWebhook(id, wrong))
          .isInstanceOfSatisfying(CommerceError.class, e -> assertThat(e.status()).isEqualTo(409));
    }

    assertThat(premium.active(customer)).isFalse();
    verifyNoInteractions(outbox);
  }

  @Test
  void anEventForAnotherCustomersPurchaseNeverActivatesTheCaller() {
    var stranger = Ids.next();
    var theirs = premium.checkout(stranger, "stranger-key-00000000", RETURN).paymentId();
    premium.checkout(customer, "first-key-0000000000", RETURN);

    payments.confirmSignedWebhook(theirs, paid("pi_theirs"));

    assertThat(premium.active(stranger)).isTrue();
    assertThat(premium.active(customer)).isFalse();
  }
}
