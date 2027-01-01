package io.roomscanner.customer.discovery.fixtures;

import io.roomscanner.customer.discovery.application.SearchProviders.Category;
import io.roomscanner.customer.discovery.application.SearchProviders.RoomType;
import io.roomscanner.customer.discovery.fixtures.FixturePmsHotel.Amenity;
import io.roomscanner.customer.discovery.fixtures.FixturePmsHotel.City;
import io.roomscanner.customer.discovery.fixtures.FixturePmsHotel.Room;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * One partner order as the PMS sees it. Its events are worked out again from the earliest copy of
 * each request, so a repeated message or a restart changes nothing.
 *
 * <p>By default, a create received at or before expiry simulates a timely payment. The explicit
 * late-payment scenario simulates money taken after expiry. No payment page exists.
 */
final class FixturePmsBooking {
  /** The website's fixed partner room. */
  static final String LOTUS_ROOM = "8cc667ad-ddec-470a-98b5-a21a8eac2994";

  private static final String LOTUS_PROVIDER = "10b585c2-146d-4be1-aefb-bffe77ba0749";
  private static final FixturePmsHotel LOTUS =
      new FixturePmsHotel(
          City.HANOI,
          "Hanoi Lotus Hotel",
          Category.HOTEL,
          List.of(
              new Room("Lotus Double", RoomType.DOUBLE_BED, Set.of(Amenity.FREE_WIFI), 20, 60)));

  static final String CREATE_RESOLVED = "CREATE_RESOLVED";
  static final String CONFIRMED = "BOOKING_CONFIRMED";
  static final String CANCELLED = "BOOKING_CANCELLED";
  static final String CANCELLATION_REFUSED = "CANCELLATION_REFUSED";
  static final String FUNDS_UPDATED = "FUNDS_UPDATED";
  private static final String CUSTOMER = "CUSTOMER";
  private static final String RECEPTIONIST = "RECEPTIONIST";

  private static final Duration PRICE_VALID = Duration.ofMinutes(15);

  /** Until an unknown result is known. */
  private static final Duration LOOKUP = Duration.ofSeconds(10);

  /** Long enough to see a booking waiting, and to cancel it before the hotel answers. */
  private static final Duration APPROVAL = Duration.ofSeconds(15);

  private static final Duration HOTEL_CANCELS_AFTER = Duration.ofSeconds(30);

  /** Between two states of a refund. */
  private static final Duration REFUND = Duration.ofSeconds(15);

  /** A cancellation sent just before an event may be read just after it. It still counts. */
  private static final Duration MESSAGE_DELAY = Duration.ofSeconds(2);

  /** The hotel knows of no payment to return. */
  private static final Set<String> REFUSED_WITHOUT_PAYMENT =
      Set.of("PAYMENT_NOT_COMPLETED", "INVALID_REQUEST", "QUOTE_NOT_FOUND");

  private static final int FIRST_PRICED_ATTEMPT = 3;

  record Guests(Integer adults, Integer children) {}

  record QuoteRequest(
      String roomId,
      String squadCode,
      LocalDate checkIn,
      LocalDate checkOut,
      Integer quantity,
      String orderId,
      String replacesOrderId,
      Guests guests,
      String successUrl,
      String cancelUrl) {
    boolean isUsable() {
      return orderId != null && checkIn != null && checkOut != null && quantity != null;
    }

    int nights() {
      return Math.toIntExact(ChronoUnit.DAYS.between(checkIn, checkOut));
    }
  }

  record Payment(String mode, String paymentSessionId) {}

  record CreateRequest(
      String orderId,
      String quoteId,
      String roomId,
      String squadCode,
      LocalDate checkIn,
      LocalDate checkOut,
      Integer quantity,
      Integer adults,
      Integer children,
      Payment payment) {
    private boolean matches(QuoteRequest quoted) {
      return Objects.equals(roomId, quoted.roomId())
          && Objects.equals(squadCode, quoted.squadCode())
          && Objects.equals(checkIn, quoted.checkIn())
          && Objects.equals(checkOut, quoted.checkOut())
          && Objects.equals(quantity, quoted.quantity())
          && Objects.equals(new Guests(adults, children), quoted.guests());
    }
  }

  record CancelRequest(String orderId, String reason, Instant requestedAt) {}

  /** A room that partners may book, with its hotel. */
  record Listing(FixturePmsHotel hotel, Room room, String providerId, String roomId) {
    private static Listing find(String roomId) {
      if (LOTUS_ROOM.equals(roomId))
        return new Listing(LOTUS, LOTUS.rooms().getFirst(), LOTUS_PROVIDER, LOTUS_ROOM);
      return FixturePmsHotel.ALL.stream()
          .flatMap(
              hotel ->
                  hotel.rooms().stream()
                      .map(room -> new Listing(hotel, room, hotel.id(), hotel.roomId(room))))
          .filter(listing -> listing.roomId().equals(roomId))
          .findFirst()
          .orElse(null);
    }
  }

  /** Why there is no price. The reason is null unless an earlier order is in the way. */
  record PriceRefusal(String code, boolean isRetryable, String reason) {
    PriceRefusal(String code) {
      this(code, false, null);
    }
  }

  record Refund(int version, String status, String failureReason) {
    static final Refund PENDING = new Refund(1, "PENDING", null);

    static Refund succeeded(int version) {
      return new Refund(version, "SUCCEEDED", null);
    }

    static Refund failed(int version) {
      return new Refund(version, "FAILED", "GATEWAY_DECLINED");
    }
  }

  /**
   * One outcome. The code is a failure or refusal, the refund is null when no money moves, and
   * hasBooking is false when the hotel never made one.
   */
  record Event(
      Instant at, String type, String code, String cancelledBy, Refund refund, boolean hasBooking) {
    String id(String orderId) {
      boolean isRefund = type.equals(FUNDS_UPDATED);
      return FixtureBooking.stableId("pms-" + type, orderId, isRefund ? refund.version() : 0);
    }
  }

  private record Received<T>(T request, Instant at) {
    static <T> Received<T> earliest(Received<T> known, T request, Instant at) {
      return known == null || at.isBefore(known.at()) ? new Received<>(request, at) : known;
    }
  }

  private final String orderId;
  private final Set<String> sent = new HashSet<>();
  private Received<QuoteRequest> quote;
  private Received<CreateRequest> create;
  private Received<CancelRequest> cancel;

  FixturePmsBooking(String orderId) {
    this.orderId = orderId;
  }

  String pmsBookingId() {
    return id("pms-booking");
  }

  String bookingId() {
    return id("pms-hotel-booking");
  }

  String quoteId() {
    return id("pms-quote");
  }

  String paymentSessionId() {
    return id("pms-payment-session");
  }

  private String id(String kind) {
    return FixtureBooking.stableId(kind, orderId, 0);
  }

  QuoteRequest stay() {
    return quote.request();
  }

  Listing listing() {
    return Listing.find(stay().roomId());
  }

  int total() {
    return listing().room().price() * stay().nights() * stay().quantity();
  }

  Instant expiresAt() {
    return quote.at().plus(PRICE_VALID);
  }

  Instant bookedAt() {
    return create.at();
  }

  String cancellationReason() {
    return cancel == null ? null : cancel.request().reason();
  }

  FixturePmsCase choice() {
    return quote == null
        ? FixturePmsCase.NORMAL
        : FixturePmsCase.of(stay().quantity(), stay().nights());
  }

  /** Returns null when the price can be given. */
  PriceRefusal quote(QuoteRequest request, int attempt, Instant at) {
    // A request that can never get a price must not block a valid one.
    if (quote == null && priceRefusal(request) != null) return priceRefusal(request);
    quote = Received.earliest(quote, request, at);
    if (!request.equals(stay())) return new PriceRefusal("QUOTE_MISMATCH");
    if (choice() == FixturePmsCase.PRICE_AT_THIRD_TRY && attempt < FIRST_PRICED_ATTEMPT)
      return new PriceRefusal("BOOKING_UNAVAILABLE", true, null);
    return null;
  }

  private static PriceRefusal priceRefusal(QuoteRequest stay) {
    var listing = Listing.find(stay.roomId());
    if (listing == null || !listing.hotel().city().owner().equals(stay.squadCode()))
      return new PriceRefusal("ROOM_NOT_FOUND");
    if (stay.nights() < 1) return new PriceRefusal("INVALID_DATE_RANGE");
    if (stay.quantity() < 1) return new PriceRefusal("INVALID_QUANTITY");
    if (stay.quantity() > listing.room().quantity()) return new PriceRefusal("NOT_ENOUGH_ROOMS");
    if (!hasGuestsAndAddresses(stay)) return new PriceRefusal("INVALID_REQUEST");
    boolean isReplacement = stay.replacesOrderId() != null;
    var choice = FixturePmsCase.of(stay.quantity(), stay.nights());
    return switch (choice) {
      case PRICE_UNAVAILABLE -> new PriceRefusal("BOOKING_UNAVAILABLE", true, null);
      case EARLIER_PAYMENT_OPEN ->
          isReplacement
              ? new PriceRefusal("BOOKING_UNAVAILABLE", true, "PREVIOUS_SESSION_NOT_CLOSED")
              : null;
      case EARLIER_ORDER_PAID ->
          isReplacement ? new PriceRefusal("QUOTE_MISMATCH", false, "PREVIOUS_ORDER_PAID") : null;
      default -> {
        var code = choice.priceRefusal();
        yield code == null ? null : new PriceRefusal(code);
      }
    };
  }

  private static boolean hasGuestsAndAddresses(QuoteRequest stay) {
    var guests = stay.guests();
    return guests != null
        && guests.adults() != null
        && guests.adults() > 0
        && guests.children() != null
        && guests.children() >= 0
        && stay.successUrl() != null
        && stay.cancelUrl() != null;
  }

  boolean hasPrice() {
    return quote != null;
  }

  /** Only a request that {@link #isBound} may be stored. */
  void create(CreateRequest request, Instant at) {
    create = Received.earliest(create, request, at);
  }

  void cancel(CancelRequest request, Instant at) {
    cancel = Received.earliest(cancel, request, at);
  }

  /** The code that refuses the booking request, or null. */
  String createRefusal() {
    if (!create.request().matches(stay())) return "QUOTE_MISMATCH";
    // A late create alone says nothing about payment. Only this fixture asserts a late charge.
    if (choice() == FixturePmsCase.BOOKING_QUOTE_EXPIRED) return "QUOTE_EXPIRED";
    if (create.at().isAfter(expiresAt())) return "PAYMENT_NOT_COMPLETED";
    return choice().bookingRefusal();
  }

  /** Otherwise the request may belong to another order, so it must not change this one. */
  boolean isBound(CreateRequest request) {
    return quoteId().equals(request.quoteId())
        && request.payment() != null
        && paymentSessionId().equals(request.payment().paymentSessionId());
  }

  /** True while only a later outcome can tell the result of the booking request. */
  boolean isCreateUnknown() {
    return cancelCameFirst()
        || switch (choice()) {
          case RESULT_UNKNOWN_THEN_BOOKED,
              RESULT_UNKNOWN_THEN_REFUNDED,
              RESULT_UNKNOWN_THEN_TOO_LATE,
              RESULT_NEVER_KNOWN ->
              true;
          default -> false;
        };
  }

  private boolean cancelCameFirst() {
    return cancel != null && (create == null || cancel.at().isBefore(create.at()));
  }

  /** The code that refuses the cancellation, or null. */
  String cancelRefusal() {
    if (cancelCameFirst()) return null;
    if (createRefusal() != null || hadFailedBefore(cancel.at())) return "INVALID_REQUEST";
    if (hotelCancellation() != null) return null;
    if (choice().cancelRefusal() != null) return choice().cancelRefusal();
    return isPastCheckIn() ? "CANCELLATION_NOT_ALLOWED" : null;
  }

  /** Why the policy does not allow the cancellation, or null for every other answer. */
  String denyReason() {
    if (!"CANCELLATION_NOT_ALLOWED".equals(cancelRefusal())) return null;
    return choice().denyReason() == null ? "PAST_CHECKIN" : choice().denyReason();
  }

  private boolean isPastCheckIn() {
    var today = LocalDate.ofInstant(cancel.at(), ZoneId.of(listing().hotel().city().timeZone));
    return !today.isBefore(stay().checkIn());
  }

  /** The hotel's own earlier cancellation, which stays the result, or null. */
  private Event hotelCancellation() {
    return hotelEvents().stream()
        .filter(event -> event.type().equals(CANCELLED) && !event.at().isAfter(cancel.at()))
        .findFirst()
        .orElse(null);
  }

  private boolean hadFailedBefore(Instant time) {
    return hotelEvents().stream()
        .anyMatch(
            event ->
                event.type().equals(CREATE_RESOLVED)
                    && event.code() != null
                    && !event.at().isAfter(time));
  }

  /** The cancellation that the customer sees, or null when it was refused. */
  Event cancellation() {
    if (cancelRefusal() != null) return null;
    if (!cancelCameFirst() && hotelCancellation() != null) return hotelCancellation();
    return events().stream()
        .filter(event -> event.type().equals(CANCELLED))
        .findFirst()
        .orElseThrow();
  }

  /** The outcomes that CP has not been told about since this object was created. */
  List<Event> unsent(Instant now) {
    var events = events();
    boolean isNewestFirst = choice() == FixturePmsCase.NEWEST_FIRST;
    if (isNewestFirst && events.stream().anyMatch(event -> !isDue(event, now))) return List.of();
    var unsent =
        events.stream()
            .filter(event -> isDue(event, now))
            .filter(event -> sent.add(event.id(orderId)))
            .toList();
    return isNewestFirst ? unsent.reversed() : unsent;
  }

  private static boolean isDue(Event event, Instant now) {
    return !event.at().plus(MESSAGE_DELAY).isAfter(now);
  }

  private List<Event> events() {
    var events = new ArrayList<>(create == null ? List.<Event>of() : hotelEvents());
    if (cancel != null) applyCancellation(events);
    // Sorting keeps the order of events with the same time.
    events.sort(Comparator.comparing(Event::at));
    return events;
  }

  private void applyCancellation(List<Event> events) {
    var at = cancel.at();
    if (cancelCameFirst()) {
      events.clear();
      events.add(cancelledByCustomer(at, null, false));
      if (create != null) events.add(failed(create.at(), "CANCELLED", null));
      return;
    }
    var isLate =
        switch (choice()) {
          case CANCEL_LOST, CANCEL_UNKNOWN_THEN_DONE, CANCEL_UNKNOWN_THEN_REFUSED -> true;
          default -> false;
        };
    var decidedAt = isLate ? at.plus(LOOKUP) : at;
    if (cancelRefusal() != null) {
      boolean hasBooking = createRefusal() == null && !hadFailedBefore(at);
      events.add(
          new Event(decidedAt, CANCELLATION_REFUSED, cancelRefusal(), null, null, hasBooking));
      return;
    }
    if (hotelCancellation() != null) return;
    if (hasNoBooking()) {
      // The hotel still returns the payment on its own.
      events.removeIf(event -> event.type().equals(CREATE_RESOLVED));
      events.add(failed(at, "CANCELLED", null));
      events.add(cancelledByCustomer(at, null, false));
      return;
    }
    events.removeIf(event -> !event.type().equals(CREATE_RESOLVED) && event.at().isAfter(at));
    if (choice() == FixturePmsCase.RESULT_NEVER_KNOWN) events.add(created(at));
    boolean isRefunded = choice() != FixturePmsCase.CANCEL_WITHOUT_REFUND;
    events.add(cancelledByCustomer(decidedAt, isRefunded ? Refund.PENDING : null, true));
    events.addAll(refundResults(decidedAt));
  }

  private List<Event> refundResults(Instant from) {
    var next = from.plus(REFUND);
    var last = next.plus(REFUND);
    return switch (choice()) {
      case CANCEL_WITHOUT_REFUND -> List.of();
      case REFUND_FAILS -> List.of(funds(next, Refund.failed(2)));
      case REFUND_FAILS_THEN_RETURNED ->
          List.of(funds(next, Refund.failed(2)), funds(last, Refund.succeeded(3)));
      case REFUND_RETURNED_THEN_FAILS ->
          List.of(funds(next, Refund.succeeded(2)), funds(last, Refund.failed(3)));
      default -> List.of(funds(next, Refund.succeeded(2)));
    };
  }

  private boolean hasNoBooking() {
    return choice() == FixturePmsCase.RESULT_UNKNOWN_THEN_REFUNDED
        || choice() == FixturePmsCase.RESULT_UNKNOWN_THEN_TOO_LATE;
  }

  /** What happens after the booking request when the customer does not cancel. */
  private List<Event> hotelEvents() {
    var at = create.at();
    var refusal = createRefusal();
    if (refusal != null) {
      boolean wasPaid = !REFUSED_WITHOUT_PAYMENT.contains(refusal);
      return withUnusedPayment(failed(at, refusal, null), wasPaid);
    }
    var decidedAt = at.plus(APPROVAL);
    return switch (choice()) {
      case RESULT_NEVER_KNOWN -> List.of();
      case RESULT_UNKNOWN_THEN_TOO_LATE ->
          withUnusedPayment(failed(decidedAt, "DEADLINE_EXPIRED", null), true);
      case RESULT_UNKNOWN_THEN_REFUNDED -> {
        var returned = Refund.succeeded(2);
        yield List.of(
            unusedPayment(decidedAt, Refund.PENDING),
            unusedPayment(decidedAt.plus(REFUND), returned),
            failed(decidedAt.plus(REFUND), "NOT_CREATED", returned));
      }
      case RESULT_LOST, RESULT_UNKNOWN_THEN_BOOKED ->
          List.of(created(at.plus(LOOKUP)), confirmed(decidedAt));
      case HOTEL_NEVER_DECIDES -> List.of(created(at));
      case HOTEL_DECLINES -> List.of(created(at), byHotel(decidedAt), refunded(decidedAt));
      case HOTEL_CANCELS, NEWEST_FIRST -> {
        var cancelledAt = decidedAt.plus(HOTEL_CANCELS_AFTER);
        yield List.of(
            created(at), confirmed(decidedAt), byHotel(cancelledAt), refunded(cancelledAt));
      }
      default -> List.of(created(at), confirmed(decidedAt));
    };
  }

  private static List<Event> withUnusedPayment(Event failed, boolean wasPaid) {
    if (!wasPaid) return List.of(failed);
    var at = failed.at();
    return List.of(
        failed,
        unusedPayment(at, Refund.PENDING),
        unusedPayment(at.plus(REFUND), Refund.succeeded(2)));
  }

  /** The refund of a payment that never led to a booking. */
  private static Event unusedPayment(Instant at, Refund refund) {
    return new Event(at, FUNDS_UPDATED, null, null, refund, false);
  }

  private static Event created(Instant at) {
    return new Event(at, CREATE_RESOLVED, null, null, null, true);
  }

  private static Event failed(Instant at, String code, Refund refund) {
    return new Event(at, CREATE_RESOLVED, code, null, refund, false);
  }

  private static Event confirmed(Instant at) {
    return new Event(at, CONFIRMED, null, null, null, true);
  }

  private static Event byHotel(Instant at) {
    return new Event(at, CANCELLED, null, RECEPTIONIST, Refund.PENDING, true);
  }

  private static Event cancelledByCustomer(Instant at, Refund refund, boolean hasBooking) {
    return new Event(at, CANCELLED, null, CUSTOMER, refund, hasBooking);
  }

  private static Event funds(Instant at, Refund refund) {
    return new Event(at, FUNDS_UPDATED, null, null, refund, true);
  }

  private static Event refunded(Instant pendingAt) {
    return funds(pendingAt.plus(REFUND), Refund.succeeded(2));
  }
}
