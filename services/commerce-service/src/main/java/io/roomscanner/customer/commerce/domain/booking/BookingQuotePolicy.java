package io.roomscanner.customer.commerce.domain.booking;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Currency;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

/** Request and owner-price rules for the pinned checkout contract, independent of any transport. */
public final class BookingQuotePolicy {
    private static final Pattern CITY_CODE = Pattern.compile("[A-Z]{2}-[A-Z]{3}");

    private BookingQuotePolicy() {
    }

    public record Stay(
            UUID providerId, UUID roomId, String cityCode, LocalDate checkInDate,
            LocalDate checkOutDate, int roomQuantity, int adults, int children) {

        public Stay {
            Objects.requireNonNull(providerId, "providerId");
            Objects.requireNonNull(roomId, "roomId");
            if (cityCode == null || !CITY_CODE.matcher(cityCode).matches()) {
                throw new IllegalArgumentException("cityCode must match the AA-BBB pattern");
            }
            Objects.requireNonNull(checkInDate, "checkInDate");
            if (checkOutDate == null || !checkOutDate.isAfter(checkInDate)) {
                throw new IllegalArgumentException("Check-out must be after check-in");
            }
            if (adults < 1 || children < 0 || roomQuantity < 1 || roomQuantity > (long) adults + children) {
                throw new IllegalArgumentException("Invalid traveller counts or room quantity");
            }
        }
    }

    /** Final payable amount from the owner; the recorded discount is already reflected in the total. */
    public record OwnerPrice(Currency currency, long amountMinor, long discountAmountMinor) {
        public OwnerPrice {
            Objects.requireNonNull(currency, "currency");
            if (amountMinor < 0 || discountAmountMinor < 0) {
                throw new IllegalArgumentException("Owner quote amounts must be non-negative");
            }
        }
    }

    /** Apply to a new checkout only, after the caller has ruled out recovery of a prior attempt. */
    public static boolean isExpiredForNewCapture(Instant expiresAt, Instant now) {
        Objects.requireNonNull(expiresAt, "expiresAt");
        return !Objects.requireNonNull(now, "now").isBefore(expiresAt);
    }
    /** A saved quote's owner-issued reference and immutable monetary terms, never a catalogue price. */
    public record OwnerTerms(String ownerQuoteId, OwnerPrice price, Instant expiresAt) {
        public OwnerTerms {
            if (ownerQuoteId == null || ownerQuoteId.isBlank()) {
                throw new IllegalArgumentException("An authoritative owner quote ID is required");
            }
            Objects.requireNonNull(price, "price");
            Objects.requireNonNull(expiresAt, "expiresAt");
        }
    }

    public record AcceptedQuote(UUID customerId, UUID handle, Stay stay, OwnerTerms terms) {
        public AcceptedQuote {
            Objects.requireNonNull(customerId, "customerId");
            Objects.requireNonNull(handle, "handle");
            Objects.requireNonNull(stay, "stay");
            Objects.requireNonNull(terms, "terms");
        }
    }

    public enum NewCaptureDecision {
        NOT_FOUND, SUPERSEDED, STAY_CHANGED, EXPIRED, OWNER_UNAVAILABLE, TERMS_CHANGED, ELIGIBLE
    }

    /**
     * A pre-capture check, not authorization to charge. Call after durable replay/recovery
     * lookup. Resolve and revalidate the owner using the stored route and acquire the
     * same durable intent for capture/refresh; this policy does neither.
     */
    public static NewCaptureDecision checkNewCapture(
            UUID authenticatedCustomerId, UUID currentHandle, Stay requestedStay,
            AcceptedQuote accepted, Optional<OwnerTerms> revalidatedTerms, Instant now) {
        if (accepted == null || !accepted.customerId().equals(authenticatedCustomerId)) {
            return NewCaptureDecision.NOT_FOUND;
        }
        if (!accepted.handle().equals(currentHandle)) {
            return NewCaptureDecision.SUPERSEDED;
        }
        if (!accepted.stay().equals(requestedStay)) {
            return NewCaptureDecision.STAY_CHANGED;
        }
        if (isExpiredForNewCapture(accepted.terms().expiresAt(), now)) {
            return NewCaptureDecision.EXPIRED;
        }
        return Objects.requireNonNull(revalidatedTerms, "revalidatedTerms")
                .map(terms -> terms.equals(accepted.terms())
                        ? NewCaptureDecision.ELIGIBLE : NewCaptureDecision.TERMS_CHANGED)
                .orElse(NewCaptureDecision.OWNER_UNAVAILABLE);
    }
}
