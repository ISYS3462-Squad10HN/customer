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
import java.util.function.Supplier;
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
      UUID orderId,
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

  private record Claim(UUID bookingId, UUID newPaymentId, OwnerQuotes.Ask toConfirm) {}

  public Price quote(UUID customer, String key, QuoteRequest request) {
    var draft = withoutKeeping(() -> draft(customer, key, request));
    if (draft.replay() != null) return draft.replay();
    // The owner may take several seconds, so no lock or connection is held while it answers.
    var offer = provider.quote(draft.ask());
    return tx.execute(transaction -> save(customer, key, request, draft.ask(), offer));
  }

  private record Draft(Price replay, OwnerQuotes.Ask ask) {}

  private Draft draft(UUID customer, String key, QuoteRequest request) {
    UUID prior = repository.reserveKey(customer, "QUOTE", key, fingerprint(request));
    if (prior != null) return new Draft(price(repository.lockQuote(customer, prior).quote()), null);
    CheckoutAdmission.requireOpen(checkoutEnabled);
    checkMarketAndDates(request.stay());
    var previous = refreshed(customer, request);
    var until = membership.validUntil(customer);
    if (request.appliedDiscountId() != null && until == null) throw changed();
    boolean repriced = request.reprice() || (previous != null && previous.repriced());
    return new Draft(null, new OwnerQuotes.Ask(Ids.next(), request.stay(), until, repriced, null));
  }

  /** Repeat every check under the lock: another tab may have refreshed or paid in the meantime. */
  private Price save(
      UUID customer,
      String key,
      QuoteRequest request,
      OwnerQuotes.Ask ask,
      OwnerQuotes.Offer offer) {
    UUID prior = repository.reserveKey(customer, "QUOTE", key, fingerprint(request));
    if (prior != null) return price(repository.lockQuote(customer, prior).quote());
    CheckoutAdmission.requireOpen(checkoutEnabled);
    var previous = refreshed(customer, request);
    if (request.appliedDiscountId() != null
        && !request.appliedDiscountId().equals(offer.appliedDiscountId())) throw changed();
    var until = ask.membershipValidUntil();
    checkDiscountEligibility(until, offer);
    // Stripe reports charge creation in whole seconds, and the database keeps only microseconds.
    var expires = offer.terms().expiresAt().truncatedTo(ChronoUnit.SECONDS);
    // A member price cannot outlive the membership that earned it (API #41, #24).
    if (until != null && until.isBefore(expires)) expires = until;
    var terms = new OwnerTerms(offer.terms().ownerQuoteId(), offer.terms().price(), expires);
    var quote = new AcceptedQuote(customer, Ids.next(), request.stay(), terms);
    repository.saveQuote(
        new Snapshot(
            quote,
            ask.orderId(),
            previous == null ? Ids.next() : previous.intentId(),
            quote.handle(),
            null,
            offer.providerName(),
            offer.roomName(),
            offer.appliedDiscountId(),
            until,
            ask.repriced()),
        previous == null);
    repository.bindKey(customer, "QUOTE", key, quote.handle());
    return price(quote);
  }

  /** The latest unpaid terms this request refreshes, locked, or null for a first quote. */
  private Snapshot refreshed(UUID customer, QuoteRequest request) {
    if (request.refreshOf() == null) {
      if (request.reprice())
        throw new CommerceError(
            400, "VALIDATION_FAILED", "Only a refreshed quote can be repriced.");
      return null;
    }
    var previous = repository.lockQuote(customer, request.refreshOf());
    if (previous.bookingId() != null
        && !repository.find(customer, previous.bookingId()).paymentStatus().equals("FAILED")) {
      throw new CommerceError(
          409,
          "CHECKOUT_IN_PROGRESS",
          "Check your existing order before requesting another quote.");
    }
    if (!previous.quote().stay().equals(request.stay())) throw changed();
    // Another tab may have superseded a replayed quote. Refresh from the latest terms
    // under the same intent lock; never make the stale handle payable again.
    if (!previous.currentHandle().equals(request.refreshOf())) {
      previous = repository.lockQuote(customer, previous.currentHandle());
      if (!previous.quote().stay().equals(request.stay())) throw changed();
    }
    return previous;
  }

  private <T> T withoutKeeping(Supplier<T> checks) {
    return tx.execute(
        transaction -> {
          transaction.setRollbackOnly();
          return checks.get();
        });
  }

  public Result checkout(UUID customer, String key, CheckoutRequest request) {
    Claim claim =
        tx.execute(
            transaction -> {
              var first = claim(customer, key, request, null);
              if (first.toConfirm() != null) transaction.setRollbackOnly();
              return first;
            });
    if (claim.toConfirm() != null) {
      var offer = provider.quote(claim.toConfirm());
      claim = tx.execute(transaction -> claim(customer, key, request, offer));
    }
    // TransactionTemplate returns only after commit. No network capture happens under the intent
    // lock.
    if (claim.newPaymentId() != null)
      payments.capture(claim.newPaymentId(), request.paymentMethodToken());
    return result(repository.find(customer, claim.bookingId()));
  }

  /** Without an offer, a new capture only reports what the owner must confirm first. */
  private Claim claim(
      UUID customer, String key, CheckoutRequest request, OwnerQuotes.Offer confirmed) {
    String hash = fingerprint(request);
    UUID prior = repository.reserveKey(customer, "CHECKOUT", key, hash);
    if (prior != null) return new Claim(prior, null, null);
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
      return new Claim(bookingId, null, null);
    }
    if (decision == Refusal.QUOTE_EXPIRED) throw expired();
    if (decision != NewClaim.INSTANCE
        || !accepted.stay().equals(request.stay())
        || (request.appliedDiscountId() != null
            && !Objects.equals(snapshot.discountId(), request.appliedDiscountId())))
      throw changed();

    CheckoutAdmission.requireOpen(checkoutEnabled);
    if (!demo && !payments.cardInputAvailable(publishableKey)) {
      throw new CommerceError(409, "CARD_PAYMENTS_OFF", "Card payments are not available here.");
    }
    checkMarketAndDates(accepted.stay());
    if (!Objects.equals(snapshot.validUntil(), membership.validUntil(customer))) throw changed();
    if (confirmed == null) {
      return new Claim(
          null,
          null,
          new OwnerQuotes.Ask(
              snapshot.orderId(),
              accepted.stay(),
              snapshot.validUntil(),
              snapshot.repriced(),
              accepted.terms()));
    }
    // The owner is authoritative even when the browser omits an optional discount ID.
    // Equal prices do not imply the same accepted discount.
    checkDiscountEligibility(snapshot.validUntil(), confirmed);
    if (!Objects.equals(snapshot.discountId(), confirmed.appliedDiscountId())) throw changed();
    // CP may have shortened the owner's expiry. An owner expiry before that is a changed term.
    var expires = accepted.terms().expiresAt();
    if (confirmed.terms().expiresAt().isBefore(expires)) expires = confirmed.terms().expiresAt();
    var owner =
        new OwnerTerms(confirmed.terms().ownerQuoteId(), confirmed.terms().price(), expires);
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

    // The browser and the owner share one order ID. Only a retry after a decline needs its own.
    UUID bookingId = attempt == null ? snapshot.orderId() : Ids.next();
    UUID paymentId = Ids.next();
    repository.claim(snapshot, bookingId, paymentId);
    repository.bindKey(customer, "CHECKOUT", key, bookingId);
    return new Claim(bookingId, paymentId, null);
  }

  @Scheduled(fixedDelay = 30000)
  public void expireUnsent() {
    repository.expireUnsent(clock.instant());
  }

  public Result recover(UUID customer, UUID handle) {
    return result(recoverBooking(customer, handle));
  }

  /** Read the intent's current booking, including a failed payment, without replaying checkout. */
  public Booking recoverBooking(UUID customer, UUID handle) {
    return tx.execute(
        transaction -> {
          UUID bookingId = repository.lockQuote(customer, handle).bookingId();
          if (bookingId == null)
            throw new CommerceError(
                404, "NOT_FOUND", "No booking has been submitted for this quote.");
          return repository.find(customer, bookingId);
        });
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

  static String fingerprint(Object request) {
    try {
      return HexFormat.of()
          .formatHex(MessageDigest.getInstance("SHA-256").digest(JSON.writeValueAsBytes(request)));
    } catch (NoSuchAlgorithmException impossible) {
      throw new IllegalStateException(impossible);
    }
  }

  /** Each country where a stay can be booked has one time zone. */
  public static Optional<ZoneId> marketZone(String cityCode) {
    return switch (cityCode.substring(0, 2)) {
      case "JP" -> Optional.of(TOKYO);
      case "KR" -> Optional.of(SEOUL);
      default -> Optional.empty();
    };
  }

  private void checkMarketAndDates(Stay stay) {
    ZoneId zone =
        marketZone(stay.cityCode())
            .orElseThrow(
                () ->
                    new CommerceError(
                        503, "SERVICE_UNAVAILABLE", "Partner checkout is unavailable."));
    LocalDate today = LocalDate.now(clock.withZone(zone));
    if (stay.checkInDate().isBefore(today) || stay.checkOutDate().isAfter(today.plusYears(1))) {
      throw new CommerceError(400, "VALIDATION_FAILED", "Select a stay within the next year.");
    }
  }

  private static void checkDiscountEligibility(Instant membershipUntil, OwnerQuotes.Offer offer) {
    // The pinned Provider discount policy is Premium-only; a Standard price cannot carry it.
    if (membershipUntil == null
        && (offer.appliedDiscountId() != null || offer.terms().price().discountAmountMinor() > 0))
      throw changed();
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
