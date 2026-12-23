package io.roomscanner.customer.commerce.application;

import io.roomscanner.customer.commerce.CommerceError;
import io.roomscanner.customer.commerce.Ids;
import io.roomscanner.customer.commerce.application.CommerceStore.Booking;
import io.roomscanner.customer.commerce.domain.booking.BookingQuotePolicy;
import io.roomscanner.customer.commerce.domain.booking.BookingQuotePolicy.*;
import io.roomscanner.customer.commerce.domain.booking.CheckoutClaimPolicy;
import io.roomscanner.customer.commerce.domain.booking.CheckoutClaimPolicy.*;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

@Service
@Profile("commerce")
public class BookingCheckoutService {
  private static final ZoneId TOKYO = ZoneId.of("Asia/Tokyo");
  private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
  private static final JsonMapper JSON = new JsonMapper();
  private final CommerceStore repository;
  private final OwnerQuotes provider;
  private final PremiumMembershipService membership;
  private final BookingPaymentService payments;
  private final TransactionTemplate tx;
  private final Clock clock;

  @Value("${commerce.checkout.enabled:true}")
  private boolean checkoutEnabled = true;

  @Value("#{environment.matchesProfiles('commerce-demo')}")
  private boolean demo = true;

  @Value("${commerce.stripe.publishable-key:}")
  private String publishableKey = "";

  public BookingCheckoutService(
      CommerceStore repository,
      OwnerQuotes provider,
      PremiumMembershipService membership,
      BookingPaymentService payments,
      TransactionTemplate tx,
      Clock clock) {
    this.repository = repository;
    this.provider = provider;
    this.membership = membership;
    this.payments = payments;
    this.tx = tx;
    this.clock = clock;
  }

  public record Snapshot(
      AcceptedQuote quote,
      UUID intentId,
      UUID currentHandle,
      UUID bookingId,
      String providerName,
      String roomName,
      String discountId,
      Instant validUntil,
      boolean repriced) {}

  public record QuoteRequest(
      Stay stay, String appliedDiscountId, UUID refreshOf, boolean reprice) {}

  public record CheckoutRequest(
      Stay stay, String appliedDiscountId, UUID acceptedQuoteId, String paymentMethodToken) {}

  public record Price(
      UUID quoteId,
      String currency,
      long amountMinor,
      long discountAmountMinor,
      Instant expiresAt) {}

  public record Result(
      UUID bookingId,
      UUID paymentId,
      String status,
      String paymentStatus,
      String currency,
      long amountMinor) {}

  public record Page(List<Booking> items, String nextCursor) {}

  private record Claim(UUID bookingId, UUID newPaymentId) {}

  public Price quote(UUID customer, String key, QuoteRequest request) {
    return tx.execute(
        transaction -> {
          UUID prior = repository.reserveKey(customer, "QUOTE", key, fingerprint(request));
          if (prior != null) return price(repository.lockQuote(customer, prior).quote());

          CheckoutAdmission.requireOpen(checkoutEnabled);
          var stay = request.stay();
          checkMarketAndDates(stay);
          Snapshot previous =
              request.refreshOf() == null
                  ? null
                  : repository.lockQuote(customer, request.refreshOf());
          if (previous != null) {
            if (previous.bookingId() != null
                && !repository
                    .find(customer, previous.bookingId())
                    .paymentStatus()
                    .equals("FAILED")) {
              throw new CommerceError(
                  409,
                  "CHECKOUT_IN_PROGRESS",
                  "Check your existing order before requesting another quote.");
            }
            if (!previous.quote().stay().equals(stay)) throw changed();
            // Another tab may have superseded a replayed quote. Refresh from the latest terms
            // under the same intent lock; never make the stale handle payable again.
            if (!previous.currentHandle().equals(request.refreshOf())) {
              previous = repository.lockQuote(customer, previous.currentHandle());
              if (!previous.quote().stay().equals(stay)) throw changed();
            }
          } else if (request.reprice()) {
            throw new CommerceError(
                400, "VALIDATION_FAILED", "Only a refreshed quote can be repriced.");
          }
          var until = membership.validUntil(customer);
          if (request.appliedDiscountId() != null
              && (until == null || !"demo-premium".equals(request.appliedDiscountId()))) {
            throw changed();
          }
          boolean repriced = request.reprice() || (previous != null && previous.repriced());
          var offer = provider.quote(stay, until != null, repriced);
          // Stripe reports charge creation in whole seconds.
          var expires = clock.instant().plusSeconds(600).truncatedTo(ChronoUnit.SECONDS);
          // A member price cannot outlive the membership that earned it (API #41, #24).
          if (until != null && until.isBefore(expires)) expires = until;
          var terms = new OwnerTerms(Ids.next().toString(), offer.price(), expires);
          var quote = new AcceptedQuote(customer, Ids.next(), stay, terms);
          UUID intent = previous == null ? Ids.next() : previous.intentId();
          repository.saveQuote(
              new Snapshot(
                  quote,
                  intent,
                  quote.handle(),
                  null,
                  offer.providerName(),
                  offer.roomName(),
                  request.appliedDiscountId(),
                  until,
                  repriced),
              previous == null);
          repository.bindKey(customer, "QUOTE", key, quote.handle());
          return price(quote);
        });
  }

  public Result checkout(UUID customer, String key, CheckoutRequest request) {
    // TransactionTemplate returns only after commit. No network capture happens under the intent
    // lock.
    Claim claim = tx.execute(transaction -> claim(customer, key, request));
    if (claim.newPaymentId() != null)
      payments.capture(claim.newPaymentId(), request.paymentMethodToken());
    return result(repository.find(customer, claim.bookingId()));
  }

  private Claim claim(UUID customer, String key, CheckoutRequest request) {
    String hash = fingerprint(request);
    UUID prior = repository.reserveKey(customer, "CHECKOUT", key, hash);
    if (prior != null) return new Claim(prior, null);
    var snapshot = repository.lockQuote(customer, request.acceptedQuoteId());
    var accepted = snapshot.quote();
    var attempt =
        snapshot.bookingId() == null
            ? null
            : attempt(repository.find(customer, snapshot.bookingId()));
    var quote =
        new Quote(snapshot.currentHandle().equals(accepted.handle()), accepted.terms().expiresAt());
    // A replay must not contact the owner. A candidate for new capture is revalidated below.
    var decision =
        CheckoutClaimPolicy.decide(hash, null, attempt, quote, clock.instant(), OwnerCheck.MATCHED);
    if (decision instanceof Replay replay) {
      var bookingId = replay.attempt().bookingId();
      repository.bindKey(customer, "CHECKOUT", key, bookingId);
      return new Claim(bookingId, null);
    }
    if (decision == Refusal.QUOTE_EXPIRED) throw expired();
    if (decision != NewClaim.INSTANCE
        || !accepted.stay().equals(request.stay())
        || !Objects.equals(snapshot.discountId(), request.appliedDiscountId())) throw changed();

    CheckoutAdmission.requireOpen(checkoutEnabled);
    if (!demo && !payments.cardInputAvailable(publishableKey)) {
      throw new CommerceError(409, "CARD_PAYMENTS_OFF", "Card payments are not available here.");
    }
    checkMarketAndDates(accepted.stay());
    var offer = provider.quote(accepted.stay(), snapshot.validUntil() != null, snapshot.repriced());
    var owner =
        new OwnerTerms(
            accepted.terms().ownerQuoteId(), offer.price(), accepted.terms().expiresAt());
    if (!Objects.equals(snapshot.validUntil(), membership.validUntil(customer))) throw changed();
    var guard =
        BookingQuotePolicy.checkNewCapture(
            customer,
            snapshot.currentHandle(),
            request.stay(),
            accepted,
            Optional.of(owner),
            clock.instant());
    if (guard == NewCaptureDecision.EXPIRED) throw expired();
    if (guard != NewCaptureDecision.ELIGIBLE) throw changed();

    UUID bookingId = Ids.next();
    UUID paymentId = Ids.next();
    repository.claim(snapshot, bookingId, paymentId);
    repository.bindKey(customer, "CHECKOUT", key, bookingId);
    return new Claim(bookingId, paymentId);
  }

  @Scheduled(fixedDelay = 30000)
  public void expireUnsent() {
    repository.expireUnsent(clock.instant());
  }

  public Result recover(UUID customer, UUID handle) {
    UUID bookingId = tx.execute(transaction -> repository.lockQuote(customer, handle).bookingId());
    return result(repository.find(customer, bookingId));
  }

  public Booking detail(UUID customer, UUID bookingId) {
    return repository.find(customer, bookingId);
  }

  public Page list(UUID customer, String group, String cursor, int limit) {
    if (limit < 1 || limit > 50)
      throw new CommerceError(400, "VALIDATION_FAILED", "Page size must be 1 to 50.");
    UUID before = null;
    if (cursor != null) {
      try {
        before = UUID.fromString(cursor.substring(0, 36));
        if (!cursor.equals(cursorFor(customer, group, before, limit)))
          throw new IllegalArgumentException();
      } catch (IllegalArgumentException | IndexOutOfBoundsException invalid) {
        throw new CommerceError(
            400, "VALIDATION_FAILED", "This cursor is not valid for this booking list.");
      }
    }
    // Japan and South Korea share the same calendar day.
    var bookings =
        repository.page(customer, group, before, limit + 1, LocalDate.now(clock.withZone(TOKYO)));
    if (bookings.size() <= limit) return new Page(bookings, null);
    return new Page(
        bookings.subList(0, limit),
        cursorFor(customer, group, bookings.get(limit - 1).bookingId(), limit));
  }

  private static String cursorFor(UUID customer, String group, UUID bookingId, int limit) {
    return bookingId + "." + fingerprint(List.of(customer, group, bookingId, limit));
  }

  private static String fingerprint(Object request) {
    try {
      return HexFormat.of()
          .formatHex(MessageDigest.getInstance("SHA-256").digest(JSON.writeValueAsBytes(request)));
    } catch (NoSuchAlgorithmException impossible) {
      throw new IllegalStateException(impossible);
    }
  }

  private void checkMarketAndDates(Stay stay) {
    ZoneId zone =
        switch (stay.cityCode().substring(0, 2)) {
          case "JP" -> TOKYO;
          case "KR" -> SEOUL;
          default ->
              throw new CommerceError(
                  503, "SERVICE_UNAVAILABLE", "Partner checkout is unavailable.");
        };
    LocalDate today = LocalDate.now(clock.withZone(zone));
    if (stay.checkInDate().isBefore(today) || stay.checkOutDate().isAfter(today.plusYears(1))) {
      throw new CommerceError(400, "VALIDATION_FAILED", "Select a stay within the next year.");
    }
  }

  private static Price price(AcceptedQuote quote) {
    var p = quote.terms().price();
    return new Price(
        quote.handle(),
        p.currency().getCurrencyCode(),
        p.amountMinor(),
        p.discountAmountMinor(),
        quote.terms().expiresAt());
  }

  private static Attempt attempt(Booking booking) {
    var state =
        switch (booking.paymentStatus()) {
          case "FAILED" -> AttemptState.DECLINED;
          case "PROCESSING" -> AttemptState.PROCESSING;
          default -> AttemptState.CAPTURED;
        };
    return new Attempt(booking.bookingId(), booking.paymentId(), state);
  }

  private Result result(Booking booking) {
    // POST returns the asynchronous receipt even if GET has already advanced past dispatch.
    if ("FAILED".equals(booking.paymentStatus())) {
      if (repository.expiredUnsent(booking.paymentId())) throw expired();
      throw DeclineReason.declined(repository.declineReason(booking.paymentId()));
    }
    String status =
        switch (booking.status()) {
          case "RECONCILING_PAYMENT", "RECONCILING_DISPATCH" -> booking.status();
          default -> "AWAITING_PROVIDER";
        };
    return new Result(
        booking.bookingId(),
        booking.paymentId(),
        status,
        "RECONCILING_PAYMENT".equals(status) ? "PROCESSING" : "CAPTURED",
        booking.currency(),
        booking.amountMinor());
  }

  private static CommerceError changed() {
    return new CommerceError(409, "PRICE_CHANGED", "Review a new quote before paying.");
  }

  private static CommerceError expired() {
    return new CommerceError(409, "QUOTE_EXPIRED", "The quote expired. Request a new price.");
  }
}
