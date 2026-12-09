package io.roomscanner.customer.reviews.domain;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Objects;
import java.util.UUID;

/** Proposed internal Commerce read model, keyed by the CP order ID. */
public record BookingEligibilityEvidence(UUID orderId, UUID customerId, String providerId,
                                         long appliedRevision, ReservationStatus reservationStatus,
                                         LocalDate eligibleFrom, ZoneId propertyTimeZone) {

    public enum ReservationStatus {
        PENDING_APPROVAL, CONFIRMED, REJECTED, CANCELLED_BY_CUSTOMER, CANCELLED_BY_PROVIDER, UNKNOWN
    }

    public BookingEligibilityEvidence {
        Objects.requireNonNull(orderId, "orderId");
        Objects.requireNonNull(customerId, "customerId");
        Objects.requireNonNull(reservationStatus, "reservationStatus");
        if (providerId == null || providerId.isBlank()) {
            throw new IllegalArgumentException("Owning provider ID is required");
        }
        if (appliedRevision < 1) {
            throw new IllegalArgumentException("Applied reservation revision must be positive");
        }
        // Missing date/zone is retained as unavailable; no payment or settlement fields.
    }
}
