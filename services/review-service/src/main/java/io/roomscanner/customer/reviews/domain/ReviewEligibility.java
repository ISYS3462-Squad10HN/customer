package io.roomscanner.customer.reviews.domain;

import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** Pure Reviews-side projection and creation eligibility policy. */
public record ReviewEligibility(
    BookingEligibilityEvidence evidence,
    boolean conflictingRevision,
    long highestObservedRevision) {

  public enum Decision {
    ELIGIBLE,
    TOO_EARLY,
    NOT_CONFIRMED,
    REVOKED,
    UNAVAILABLE,
    UNAUTHORIZED
  }

  public ReviewEligibility {
    Objects.requireNonNull(evidence, "evidence");
    if (highestObservedRevision < evidence.appliedRevision()
        || (!conflictingRevision && highestObservedRevision != evidence.appliedRevision())) {
      throw new IllegalArgumentException("Invalid observed reservation revision");
    }
  }

  public ReviewEligibility(BookingEligibilityEvidence evidence, boolean conflictingRevision) {
    this(evidence, conflictingRevision, Objects.requireNonNull(evidence).appliedRevision());
  }

  public static ReviewEligibility initial(BookingEligibilityEvidence evidence) {
    return new ReviewEligibility(evidence, false);
  }

  /** Persist this transition atomically per order in the future repository. */
  public ReviewEligibility apply(BookingEligibilityEvidence incoming) {
    Objects.requireNonNull(incoming, "incoming");
    if (!evidence.orderId().equals(incoming.orderId())
        || !evidence.customerId().equals(incoming.customerId())
        || !evidence.providerId().equals(incoming.providerId())) {
      throw new IllegalArgumentException("Evidence does not match the stored order identity");
    }
    if (incoming.appliedRevision() < highestObservedRevision) {
      return this;
    }
    if (incoming.appliedRevision() == highestObservedRevision) {
      if (conflictingRevision || evidence.equals(incoming)) {
        return this;
      }
      // Contradictory data at the same revision is unsafe until reconciled.
      return new ReviewEligibility(evidence, true, highestObservedRevision);
    }
    // A committed rejection/cancellation closes this order. A higher counter
    // cannot by itself authorize reopening it. Keep the terminal evidence and
    // quarantine contradictory nonterminal snapshots until reconciled.
    if (terminal(evidence.reservationStatus()) && !terminal(incoming.reservationStatus())) {
      return new ReviewEligibility(evidence, true, incoming.appliedRevision());
    }
    return initial(incoming);
  }

  private static boolean terminal(BookingEligibilityEvidence.ReservationStatus status) {
    return switch (status) {
      case REJECTED, CANCELLED_BY_CUSTOMER, CANCELLED_BY_PROVIDER -> true;
      default -> false;
    };
  }

  /**
   * The caller supplies trusted identity and current evidence, not browser-provided IDs. Empty
   * evidence represents a missing or unavailable projection, not an ineligible stay.
   */
  public static Decision evaluate(
      UUID orderId,
      UUID authenticatedCustomerId,
      Optional<ReviewEligibility> projection,
      Instant now) {
    Objects.requireNonNull(orderId, "orderId");
    Objects.requireNonNull(projection, "projection");
    Objects.requireNonNull(now, "now");
    if (authenticatedCustomerId == null) {
      return Decision.UNAUTHORIZED;
    }
    if (projection.isEmpty()) {
      return Decision.UNAVAILABLE;
    }
    var current = projection.get();
    var booking = current.evidence();
    if (!booking.orderId().equals(orderId)) {
      return Decision.UNAVAILABLE;
    }
    if (!booking.customerId().equals(authenticatedCustomerId)) {
      return Decision.UNAUTHORIZED;
    }
    if (current.conflictingRevision()) {
      return Decision.UNAVAILABLE;
    }
    return switch (booking.reservationStatus()) {
      case CANCELLED_BY_CUSTOMER, CANCELLED_BY_PROVIDER, REJECTED -> Decision.REVOKED;
      case UNKNOWN -> Decision.UNAVAILABLE;
      case PENDING_APPROVAL -> hasStayDate(booking) ? Decision.NOT_CONFIRMED : Decision.UNAVAILABLE;
      case CONFIRMED -> {
        if (!hasStayDate(booking)) {
          yield Decision.UNAVAILABLE;
        }
        Instant eligibleAt =
            booking.eligibleFrom().atStartOfDay(booking.propertyTimeZone()).toInstant();
        yield now.isBefore(eligibleAt) ? Decision.TOO_EARLY : Decision.ELIGIBLE;
      }
    };
  }

  private static boolean hasStayDate(BookingEligibilityEvidence booking) {
    return booking.eligibleFrom() != null && booking.propertyTimeZone() != null;
  }
}
