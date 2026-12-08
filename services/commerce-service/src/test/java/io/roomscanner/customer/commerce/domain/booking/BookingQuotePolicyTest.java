package io.roomscanner.customer.commerce.domain.booking;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import io.roomscanner.customer.commerce.domain.booking.BookingQuotePolicy.OwnerPrice;
import io.roomscanner.customer.commerce.domain.booking.BookingQuotePolicy.Stay;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Currency;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class BookingQuotePolicyTest {
    private static final Currency USD = Currency.getInstance("USD");
    private static final Currency KRW = Currency.getInstance("KRW");
    private static final UUID PROVIDER = UUID.fromString("10b585c2-146d-4be1-aefb-bffe77ba0749");
    private static final UUID ROOM = UUID.fromString("8cc667ad-ddec-470a-98b5-a21a8eac2994");
    private static final LocalDate CHECK_IN = LocalDate.parse("2027-01-12");

    @Test
    void acceptsExactPartyLimitAndDoesNotOverflowWhenCountingTravellers() {
        assertThat(stay("VN-HAN", CHECK_IN.plusDays(1), 3, 2, 1).roomQuantity()).isEqualTo(3);
        assertThat(stay("KR-SEL", CHECK_IN.plusDays(1), Integer.MAX_VALUE, Integer.MAX_VALUE, 1)
                .roomQuantity()).isEqualTo(Integer.MAX_VALUE);
    }

    @Test
    void rejectsInvalidDatesAndCityShape() {
        assertThatIllegalArgumentException().isThrownBy(() -> stay("VN-HAN", CHECK_IN, 1, 1, 0));
        assertThatIllegalArgumentException().isThrownBy(() -> stay("VN-HAN", CHECK_IN.minusDays(1), 1, 1, 0));
        assertThatIllegalArgumentException().isThrownBy(() -> stay("VN-HAN", null, 1, 1, 0));
        assertThatIllegalArgumentException().isThrownBy(() -> stay("vn-han", CHECK_IN.plusDays(1), 1, 1, 0));
        assertThatIllegalArgumentException().isThrownBy(() -> stay(null, CHECK_IN.plusDays(1), 1, 1, 0));
    }

    @Test
    void rejectsNonPositiveAdultsOrRoomsAndNegativeChildrenOrTooManyRooms() {
        LocalDate checkOut = CHECK_IN.plusDays(1);
        assertThatIllegalArgumentException().isThrownBy(() -> stay("VN-HAN", checkOut, 1, 0, 1));
        assertThatIllegalArgumentException().isThrownBy(() -> stay("VN-HAN", checkOut, 1, 1, -1));
        assertThatIllegalArgumentException().isThrownBy(() -> stay("VN-HAN", checkOut, 0, 1, 0));
        assertThatIllegalArgumentException().isThrownBy(() -> stay("VN-HAN", checkOut, 2, 1, 0));
    }

    @Test
    void keepsAnAuthoritativeLocalTotalWithoutSubtractingTheDiscountAgain() {
        var price = new OwnerPrice(KRW, 165_000, 15_000);
        assertThat(price.amountMinor()).isEqualTo(165_000);
        assertThat(price.discountAmountMinor()).isEqualTo(15_000);
        assertThatIllegalArgumentException().isThrownBy(() -> new OwnerPrice(USD, -1, 0));
        assertThatIllegalArgumentException().isThrownBy(() -> new OwnerPrice(USD, 0, -1));
    }

    @Test
    void quoteAllowsZeroPayableAmountWithoutAuthorizingCapture() {
        assertThat(new OwnerPrice(USD, 0, 0).amountMinor()).isZero();
        assertThat(new OwnerPrice(KRW, 0, 10_000).currency()).isEqualTo(KRW);
        assertThat(new OwnerPrice(USD, Long.MAX_VALUE, 0).amountMinor()).isEqualTo(Long.MAX_VALUE);
    }

    @Test
    void expiryEqualityStopsOnlyNewCapture() {
        Instant expiry = Instant.parse("2027-01-10T09:15:00Z");
        assertThat(BookingQuotePolicy.isExpiredForNewCapture(expiry, expiry.minusNanos(1))).isFalse();
        assertThat(BookingQuotePolicy.isExpiredForNewCapture(expiry, expiry)).isTrue();
        assertThat(BookingQuotePolicy.isExpiredForNewCapture(expiry, expiry.plusNanos(1))).isTrue();
    }

    private static Stay stay(String cityCode, LocalDate checkOut, int rooms, int adults, int children) {
        return new Stay(PROVIDER, ROOM, cityCode, CHECK_IN, checkOut, rooms, adults, children);
    }
}
