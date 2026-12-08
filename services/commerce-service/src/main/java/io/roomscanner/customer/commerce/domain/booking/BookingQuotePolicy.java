package io.roomscanner.customer.commerce.domain.booking;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Currency;
import java.util.Objects;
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
}
