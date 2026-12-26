package io.roomscanner.customer.discovery.fixtures;

import java.util.stream.Stream;

/**
 * What happens to a partner stay. The website books one fixed hotel room, so testers choose a case
 * by the number of rooms (the group) and nights. Any other stay is normal.
 */
enum FixturePmsCase {
  NORMAL(0, 0),

  // One room: the price.
  SENT_TWICE(1, 2),
  LATE_PRICE(1, 3),
  NO_PRICE(1, 4),
  PRICE_AT_THIRD_TRY(1, 5),
  PRICE_UNAVAILABLE(1, 6),
  PRICE_ROOM_NOT_FOUND(1, 7, "ROOM_NOT_FOUND"),
  PRICE_INVALID_DATES(1, 8, "INVALID_DATE_RANGE"),
  PRICE_INVALID_QUANTITY(1, 9, "INVALID_QUANTITY"),
  PRICE_NOT_ENOUGH_ROOMS(1, 10, "NOT_ENOUGH_ROOMS"),
  PRICE_INVALID_REQUEST(1, 11, "INVALID_REQUEST"),
  PRICE_MISMATCH(1, 12, "QUOTE_MISMATCH"),
  EARLIER_PAYMENT_OPEN(1, 13),
  EARLIER_ORDER_PAID(1, 14),

  // Two rooms: the result of the booking request.
  RESULT_LOST(2, 1),
  RESULT_UNKNOWN_THEN_BOOKED(2, 2),
  RESULT_UNKNOWN_THEN_REFUNDED(2, 3),
  RESULT_UNKNOWN_THEN_TOO_LATE(2, 4),
  RESULT_NEVER_KNOWN(2, 5),
  RESULT_AFTER_CONFIRMATION(2, 6),
  BOOKING_ROOM_NOT_FOUND(2, 7, "ROOM_NOT_FOUND"),
  BOOKING_QUOTE_NOT_FOUND(2, 8, "QUOTE_NOT_FOUND"),
  BOOKING_QUOTE_EXPIRED(2, 9, "QUOTE_EXPIRED"),
  BOOKING_MISMATCH(2, 10, "QUOTE_MISMATCH"),
  BOOKING_SUPERSEDED(2, 11, "QUOTE_SUPERSEDED"),
  BOOKING_INVALID_REQUEST(2, 12, "INVALID_REQUEST"),
  BOOKING_TOO_MANY_ROOMS(2, 13, "QUANTITY_EXCEEDS_GUESTS"),
  BOOKING_NOT_PAID(2, 14, "PAYMENT_NOT_COMPLETED"),
  BOOKING_WRONG_AMOUNT(2, 15, "PAYMENT_AMOUNT_MISMATCH"),
  BOOKING_NOT_ENOUGH_ROOMS(2, 16, "NOT_ENOUGH_ROOMS"),

  // Three rooms: after the booking.
  HOTEL_NEVER_DECIDES(3, 1),
  HOTEL_DECLINES(3, 2),
  HOTEL_CANCELS(3, 3),
  NEWEST_FIRST(3, 4),
  REFUND_FAILS(3, 5),
  REFUND_FAILS_THEN_RETURNED(3, 6),
  REFUND_RETURNED_THEN_FAILS(3, 7),
  CANCEL_WITHOUT_REFUND(3, 8),
  CANCEL_PAST_CHECK_IN(3, 9, "CANCELLATION_NOT_ALLOWED"),
  CANCEL_WRONG_STATUS(3, 10, "CANCELLATION_NOT_ALLOWED"),
  CANCEL_STAY_ENDED(3, 11, "BOOKING_ENDED"),
  CANCEL_INVALID_REQUEST(3, 12, "INVALID_REQUEST"),
  CANCEL_LOST(3, 13),
  CANCEL_UNKNOWN_THEN_DONE(3, 14),
  CANCEL_UNKNOWN_THEN_REFUSED(3, 15, "CANCELLATION_NOT_ALLOWED");

  private static final int PRICE = 1;
  private static final int BOOKING = 2;
  private static final int AFTER_BOOKING = 3;

  private final int rooms;
  private final int nights;
  private final String refusal;

  FixturePmsCase(int rooms, int nights) {
    this(rooms, nights, null);
  }

  FixturePmsCase(int rooms, int nights, String refusal) {
    this.rooms = rooms;
    this.nights = nights;
    this.refusal = refusal;
  }

  static FixturePmsCase of(int rooms, long nights) {
    return Stream.of(values())
        .filter(choice -> choice.rooms == rooms && choice.nights == nights)
        .findFirst()
        .orElse(NORMAL);
  }

  int rooms() {
    return rooms;
  }

  int nights() {
    return nights;
  }

  /** The code that refuses the price, or null. */
  String priceRefusal() {
    return rooms == PRICE ? refusal : null;
  }

  /** The code that refuses the booking request, or null. */
  String bookingRefusal() {
    return rooms == BOOKING ? refusal : null;
  }

  /** The code that refuses the cancellation, or null. */
  String cancelRefusal() {
    return rooms == AFTER_BOOKING ? refusal : null;
  }

  String denyReason() {
    return switch (this) {
      case CANCEL_PAST_CHECK_IN, CANCEL_UNKNOWN_THEN_REFUSED -> "PAST_CHECKIN";
      case CANCEL_WRONG_STATUS -> "INVALID_STATUS";
      default -> null;
    };
  }
}
