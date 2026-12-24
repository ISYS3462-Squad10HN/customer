package io.roomscanner.customer.commerce.application;

import io.roomscanner.customer.commerce.application.BookingCheckoutService.Snapshot;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/** Outbound port: Commerce's own records of quotes, bookings and idempotency keys. */
public interface CommerceStore {
  UUID reserveKey(UUID customerId, String operation, String key, String fingerprint);

  void bindKey(UUID customerId, String operation, String key, UUID target);

  Snapshot lockQuote(UUID customerId, UUID handle);

  void saveQuote(Snapshot snapshot, boolean initial);

  void claim(Snapshot snapshot, UUID bookingId, UUID paymentId);

  void expireUnsent(Instant now);

  boolean expiredUnsent(UUID paymentId);

  /** The stored contract reason for a refused payment, or null when none was reliable. */
  DeclineReason declineReason(UUID paymentId);

  Booking find(UUID customerId, UUID bookingId);

  List<Booking> page(UUID customerId, String group, UUID before, int limit, LocalDate today);

  public record Booking(
      UUID bookingId,
      UUID paymentId,
      UUID providerBookingId,
      UUID providerId,
      UUID roomId,
      @com.fasterxml.jackson.annotation.JsonInclude(
              com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
          String providerName,
      String roomName,
      LocalDate checkInDate,
      LocalDate checkOutDate,
      int roomQuantity,
      int adults,
      int children,
      String status,
      String paymentStatus,
      String currency,
      long amountMinor,
      long discountAmountMinor,
      LocalDate reviewEligibleFrom,
      UUID reviewId) {}
}
