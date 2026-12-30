package io.roomscanner.customer.commerce.application;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

public interface PaymentPort {
  /** What the processor actually moved for a hotel. It can differ from the order's currency. */
  record Moved(String currency, long amountMinor, String hotelAccount) {}

  record Result(
      String status,
      String reference,
      String account,
      String currency,
      long amountMinor,
      Instant capturedAt,
      DeclineReason declineReason,
      Moved moved) {
    public Result(
        String status,
        String reference,
        String account,
        String currency,
        long amountMinor,
        Instant capturedAt,
        DeclineReason declineReason) {
      this(status, reference, account, currency, amountMinor, capturedAt, declineReason, null);
    }

    public Result(
        String status,
        String reference,
        String account,
        String currency,
        long amountMinor,
        Instant capturedAt) {
      this(status, reference, account, currency, amountMinor, capturedAt, null);
    }

    public Result(
        String status, String reference, String account, String currency, long amountMinor) {
      this(status, reference, account, currency, amountMinor, null);
    }
  }

  /** The processor refused the request before any payment existed: nothing was charged. */
  final class NotCharged extends RuntimeException {
    public NotCharged(String message) {
      super(message);
    }
  }

  /**
   * Take a booking payment once per attempt. {@code AUTHORIZED} means the money is only held:
   * finish it with {@link #collect} or {@link #cancelHold}.
   *
   * @throws NotCharged when the processor proves it created no payment
   * @throws IllegalStateException when the outcome is unknown
   */
  Result capture(UUID paymentId, String token, String currency, long amountMinor);

  /** Collect held money. A hold that already ended returns its actual outcome. */
  Result collect(UUID paymentId, String providerReference);

  /** Give up a hold so nothing is collected. A hold that already ended returns its outcome. */
  Result cancelHold(UUID paymentId, String providerReference);

  /** Read the known object, or search by original attempt. Absence is not a decline. */
  Optional<Result> lookup(UUID paymentId, String providerReference);

  /**
   * Read the original authorized refund in this processor account. Missing, unmatched, ambiguous or
   * incompletely paginated records are not proof that a refund was never sent. No caller may use
   * absence to authorize another refund.
   */
  Optional<Result> lookupRefund(UUID actionId, String originalReference);

  /**
   * As {@link #lookupRefund}, for a hotel transfer, its reversal or a payout. A known reference is
   * read directly. Without one, the action is searched for in the complete history.
   */
  Optional<Result> lookupTransfer(
      UUID actionId, String operation, String originalReference, String knownReference);

  /**
   * Execute one authorized money movement. {@code NOT_SENT} proves nothing was requested, so the
   * same action may be tried later. An exception leaves the outcome unknown.
   */
  Result settle(
      UUID actionId, String operation, String originalReference, String currency, long amountMinor);

  String account();
}
