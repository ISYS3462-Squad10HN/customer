package io.roomscanner.customer.discovery.fixtures;

import static java.nio.charset.StandardCharsets.UTF_8;

import com.fasterxml.jackson.annotation.JsonIgnore;
import io.roomscanner.customer.discovery.fixtures.FixtureQuote.Hotel;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * One order as the synthetic hotel sees it. The decisions are worked out again from the earliest
 * copy of each request, so a repeated message or another reading order changes nothing.
 */
final class FixtureBooking {
  static final String REJECTED = "REJECTED";
  static final String CANCELLED_BY_CUSTOMER = "CANCELLED_BY_CUSTOMER";
  private static final String PENDING = "PENDING_APPROVAL";
  private static final String CONFIRMED = "CONFIRMED";

  /** Long enough to see a booking waiting, and to cancel it before the hotel answers. */
  private static final Duration APPROVAL_TIME = Duration.ofSeconds(15);

  private static final Duration HOTEL_CANCELS_AFTER = Duration.ofSeconds(30);

  /** A cancellation sent just before the hotel decides may arrive just after. It still counts. */
  private static final Duration MESSAGE_DELAY = Duration.ofSeconds(2);

  // Testers choose a result by choosing a hotel. Every Japanese and Korean city has one of each.
  private static final Set<String> DECLINING_HOTELS = Set.of("Nami Hostel", "Nabi Hostel");
  private static final Set<String> CANCELLING_HOTELS = Set.of("Tsubaki Villa", "Haebit Villa");
  private static final Set<String> UNDECIDED_HOTELS = Set.of("Hikari Suites", "Haneul Suites");
  private static final Set<String> LATE_QUOTE_HOTELS = Set.of("Kiri Guesthouse", "Nuri Guesthouse");
  private static final Set<String> LOST_REPLY_HOTELS = Set.of("Sora Inn", "Boram Inn");
  private static final Set<String> REPEATING_HOTELS = Set.of("Kumo House", "Dalsoop House");

  // The length of the stay adds a delivery problem at any hotel. It cannot be tied to the hotels
  // whose room lists fail, because Commerce reads the room list before it asks for a price.
  private static final long NEWEST_FIRST_NIGHTS = 3;
  private static final long SLOW_REPLY_NIGHTS = 4;

  record Payment(
      String paymentId,
      String providerReference,
      String status,
      Long amountMinor,
      String currency,
      Instant capturedAt) {
    @JsonIgnore
    boolean isCaptured() {
      return "CAPTURED".equals(status)
          && paymentId != null
          && !paymentId.isBlank()
          && providerReference != null
          && !providerReference.isBlank()
          && amountMinor != null
          && amountMinor > 0
          && currency != null
          && !currency.isBlank()
          && capturedAt != null;
    }
  }

  record Create(
      String originSquadId,
      String orderId,
      String quoteId,
      String customerId,
      String providerId,
      String roomId,
      LocalDate checkInDate,
      LocalDate checkOutDate,
      Integer roomQuantity,
      Integer adults,
      Integer children,
      String membershipTier,
      Payment payment) {
    /** Without these a refund could not be authorised, so there is nothing safe to answer. */
    boolean isUsable() {
      return originSquadId != null
          && orderId != null
          && customerId != null
          && payment != null
          && payment.isCaptured();
    }

    private boolean matches(FixtureQuote.Request quoted) {
      return Objects.equals(providerId, quoted.providerId())
          && Objects.equals(roomId, quoted.roomId())
          && Objects.equals(checkInDate, quoted.checkInDate())
          && Objects.equals(checkOutDate, quoted.checkOutDate())
          && Objects.equals(roomQuantity, quoted.roomQuantity())
          && Objects.equals(adults, quoted.adults())
          && Objects.equals(children, quoted.children())
          && Objects.equals(membershipTier, quoted.membershipTier());
    }
  }

  record Cancel(
      String originSquadId, String orderId, String bookingId, String customerId, Payment payment) {
    boolean isUsable() {
      return originSquadId != null
          && orderId != null
          && customerId != null
          && (bookingId != null || (payment != null && payment.isCaptured()));
    }
  }

  enum CancelAnswer {
    ACCEPTED,
    REJECTED,
    TERMINAL_REJECTION,
    OUTCOME_UNKNOWN
  }

  record PaymentDecision(
      String action, String paymentActionId, long amountMinor, String currency) {}

  /** The payment is null while no money may move. */
  record Decision(
      int revision,
      String status,
      Instant at,
      Instant visibleAt,
      PaymentDecision payment,
      String rejectionCode) {}

  private record Received<T>(T request, Instant at) {
    static <T> Received<T> earliest(Received<T> known, T request, Instant at) {
      return known == null || at.isBefore(known.at()) ? new Received<>(request, at) : known;
    }
  }

  private final String orderId;
  private final List<Received<Cancel>> cancels = new ArrayList<>();
  private Received<FixtureQuote.Request> quote;
  private boolean beforeUsdCutover;
  private FixtureQuote price;
  private Received<Create> create;
  private Received<Cancel> closed;
  private int sentRevision = 1;

  FixtureBooking(String orderId) {
    this.orderId = orderId;
  }

  static String stableId(String kind, String orderId, int revision) {
    return UUID.nameUUIDFromBytes((kind + ":" + orderId + ":" + revision).getBytes(UTF_8))
        .toString();
  }

  String id() {
    return stableId("booking", orderId, 0);
  }

  Create request() {
    return create.request();
  }

  Hotel hotel() {
    return price.hotel();
  }

  FixtureQuote quote(FixtureQuote.Request request, Instant at, boolean beforeCutover) {
    // The first policy is sticky across retries. During restore, a retained old request wins
    // even if a later retry from another partition arrives first or has an earlier client clock.
    if (!beforeUsdCutover || beforeCutover) {
      var known = beforeCutover && !beforeUsdCutover ? null : quote;
      var earliest = Received.earliest(known, request, at);
      if (earliest != quote)
        price = FixtureQuote.price(earliest.request(), earliest.at(), beforeCutover);
      quote = earliest;
      beforeUsdCutover = beforeCutover;
    }
    return price;
  }

  /** An already captured order is independent evidence of the original quote policy. */
  void verifyRestoredCurrency() {
    if (quote == null
        || create == null
        || price == null
        || price.terms() == null
        || !create.request().matches(quote.request())) return;
    var captured = create.request();
    var terms = price.terms();
    var oldId = stableId("quote", orderId, 0);
    var usdId = stableId("quote-usd", orderId, 0);
    if ((terms.quoteId().equals(usdId)
            && oldId.equals(captured.quoteId())
            && "KRW".equals(captured.payment().currency()))
        || ("KRW".equals(terms.currency())
            && usdId.equals(captured.quoteId())
            && "USD".equals(captured.payment().currency()))) {
      throw new IllegalStateException(
          "Retained capture conflicts with quote cutover; restore the matched configuration");
    }
  }

  /** The answer to a create never changes. Later decisions reach CP as outcomes. */
  Decision create(Create request, Instant at) {
    if (closed != null) {
      var original = closed.request();
      return original.customerId().equals(request.customerId())
              && original.payment().equals(request.payment())
          ? closure()
          : null;
    }
    if (create != null
        && (!create.request().customerId().equals(request.customerId())
            || !create.request().payment().equals(request.payment()))) return null;
    create = Received.earliest(create, request, at);
    return decisions().getFirst();
  }

  CancelAnswer cancel(Cancel request, Instant at) {
    if (closed != null)
      return closed.request().equals(request)
          ? CancelAnswer.TERMINAL_REJECTION
          : CancelAnswer.OUTCOME_UNKNOWN;
    if (create == null) {
      if (request.bookingId() != null) return CancelAnswer.OUTCOME_UNKNOWN;
      closed = new Received<>(request, at);
      return CancelAnswer.TERMINAL_REJECTION;
    }
    if (!isAuthorised(request)) return CancelAnswer.REJECTED;
    cancels.add(new Received<>(request, at));
    return decisions().getLast().status().equals(CANCELLED_BY_CUSTOMER)
        ? CancelAnswer.ACCEPTED
        : CancelAnswer.REJECTED;
  }

  /** Set when the customer cancelled a paid order before any create arrived. */
  Decision closure() {
    return closed == null
        ? null
        : rejection(closed.at(), closed.request().payment(), "ERR_CANCELLED_BEFORE_CREATE");
  }

  /** The newest decision at that moment, or null for an order without a create or closure. */
  Decision current(Instant now) {
    if (closed != null) return closure();
    return decisions().stream()
        .filter(decision -> !decision.visibleAt().isAfter(now))
        .reduce((earlier, later) -> later)
        .orElse(null);
  }

  /** The first revision is always a reply, so only later ones are outcomes. */
  List<Decision> unsentOutcomes(Instant now) {
    var current = current(now);
    if (current == null) return List.of();
    boolean newestFirst = lasts(NEWEST_FIRST_NIGHTS);
    if (newestFirst && current.revision() < decisions().getLast().revision()) return List.of();
    var unsent =
        decisions().stream()
            .filter(decision -> decision.revision() > sentRevision)
            .filter(decision -> decision.revision() <= current.revision())
            .toList();
    sentRevision = Math.max(sentRevision, current.revision());
    return newestFirst ? unsent.reversed() : unsent;
  }

  private boolean isAuthorised(Cancel cancel) {
    if (create == null) return cancel.bookingId() == null;
    return cancel.customerId().equals(create.request().customerId())
        && (cancel.bookingId() == null || cancel.bookingId().equals(id()))
        && (cancel.payment() == null || cancel.payment().equals(create.request().payment()));
  }

  private Received<Cancel> cancellation() {
    return cancels.stream()
        .filter(cancel -> isAuthorised(cancel.request()))
        .min(Comparator.comparing(Received::at))
        .orElse(null);
  }

  private List<Decision> decisions() {
    var closure = closure();
    if (closure != null) return List.of(closure);
    if (create == null) return List.of();
    var payment = create.request().payment();
    var mismatch = mismatch();
    if (mismatch != null) return List.of(rejection(create.at(), payment, mismatch));

    var decisions = new ArrayList<Decision>();
    decisions.add(new Decision(1, PENDING, create.at(), create.at(), null, null));
    if (isAt(UNDECIDED_HOTELS)) return withCancellation(decisions);
    var decided = create.at().plus(APPROVAL_TIME);
    if (isAt(DECLINING_HOTELS)) {
      decisions.add(scheduled(2, REJECTED, decided, "ERR_BOOKING_DECLINED"));
    } else {
      decisions.add(scheduled(2, CONFIRMED, decided, null));
      if (isAt(CANCELLING_HOTELS))
        decisions.add(
            scheduled(3, "CANCELLED_BY_PROVIDER", decided.plus(HOTEL_CANCELS_AFTER), null));
    }
    return withCancellation(decisions);
  }

  private List<Decision> withCancellation(List<Decision> planned) {
    var cancel = cancellation();
    if (cancel == null) return planned;
    var made =
        new ArrayList<>(
            planned.stream().filter(decision -> !decision.at().isAfter(cancel.at())).toList());
    // A booking ID proves that the create came first, even if the clocks disagree.
    if (made.isEmpty()) made.add(planned.getFirst());
    var last = made.getLast();
    if (!last.status().equals(PENDING) && !last.status().equals(CONFIRMED)) return planned;
    int revision = last.revision() + 1;
    made.add(
        new Decision(
            revision,
            CANCELLED_BY_CUSTOMER,
            cancel.at(),
            cancel.at(),
            payment("REFUND", revision, create.request().payment()),
            null));
    return made;
  }

  private String mismatch() {
    if (quote == null) return "ERR_QUOTE_EXPIRED";
    var terms = price.terms();
    var request = create.request();
    var payment = request.payment();
    if (terms == null
        || !terms.quoteId().equals(request.quoteId())
        || !request.matches(quote.request())
        || terms.amountMinor() != payment.amountMinor()
        || !terms.currency().equals(payment.currency())) return "ERR_PRICE_MISMATCH";
    return payment.capturedAt().isBefore(terms.expiresAt()) ? null : "ERR_QUOTE_EXPIRED";
  }

  boolean quotesLate() {
    return isAt(LATE_QUOTE_HOTELS);
  }

  boolean losesReplies() {
    return isAt(LOST_REPLY_HOTELS);
  }

  boolean repliesSlowly() {
    return lasts(SLOW_REPLY_NIGHTS);
  }

  boolean repeatsMessages() {
    return isAt(REPEATING_HOTELS);
  }

  /** False for an order whose quote never arrived or named no known hotel. */
  private boolean isAt(Set<String> hotels) {
    return price != null
        && hotel() != null
        && hotels.stream().anyMatch(hotel().providerName()::endsWith);
  }

  private boolean lasts(long nights) {
    if (quote == null) return false;
    var stay = quote.request();
    return stay.checkInDate().plusDays(nights).equals(stay.checkOutDate());
  }

  private Decision scheduled(int revision, String status, Instant at, String rejectionCode) {
    var action = status.equals(CONFIRMED) ? "RELEASE" : "REFUND";
    var payment = payment(action, revision, create.request().payment());
    return new Decision(revision, status, at, at.plus(MESSAGE_DELAY), payment, rejectionCode);
  }

  private Decision rejection(Instant at, Payment captured, String code) {
    return new Decision(1, REJECTED, at, at, payment("REFUND", 1, captured), code);
  }

  private PaymentDecision payment(String action, int revision, Payment captured) {
    return new PaymentDecision(
        action,
        stableId("payment-action", orderId, revision),
        captured.amountMinor(),
        captured.currency());
  }
}
