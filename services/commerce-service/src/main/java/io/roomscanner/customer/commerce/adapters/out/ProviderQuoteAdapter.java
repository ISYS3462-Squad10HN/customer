package io.roomscanner.customer.commerce.adapters.out;

import static io.roomscanner.customer.commerce.adapters.out.RoomListing.unavailable;

import io.roomscanner.customer.commerce.CommerceError;
import io.roomscanner.customer.commerce.Ids;
import io.roomscanner.customer.commerce.adapters.out.RoomListing.ListedRoom;
import io.roomscanner.customer.commerce.application.OwnerQuotes;
import io.roomscanner.customer.commerce.domain.booking.BookingQuotePolicy.OwnerPrice;
import io.roomscanner.customer.commerce.domain.booking.BookingQuotePolicy.OwnerTerms;
import io.roomscanner.customer.commerce.domain.booking.BookingQuotePolicy.Stay;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Duration;
import java.time.temporal.ChronoUnit;
import java.util.Currency;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/** Synthetic owner for local rehearsals only. ProviderQuoteExchange asks the real one. */
@Component
@Profile("commerce-demo")
@ConditionalOnProperty(
    name = "commerce.provider.kafka.enabled",
    havingValue = "false",
    matchIfMissing = true)
public class ProviderQuoteAdapter implements OwnerQuotes {
  private static final String DISCOUNT = "demo-premium";
  private static final Duration VALIDITY = Duration.ofMinutes(10);
  private final RoomListing listing;
  private final Clock clock;

  public ProviderQuoteAdapter(RoomListing listing, Clock clock) {
    this.listing = listing;
    this.clock = clock;
  }

  @Override
  public Offer quote(Ask ask) {
    var room = listing.find(ask.stay());
    boolean premium = ask.membershipValidUntil() != null;
    // A pre-cutover rehearsal quote was accepted in won. Confirm that stored quote in its own
    // currency; never let the browser or the destination choose the currency of a fresh quote.
    boolean legacyWon =
        ask.accepted() != null
            && ask.stay().cityCode().startsWith("KR-")
            && "KRW".equals(ask.accepted().price().currency().getCurrencyCode());
    var price = price(ask.stay(), room, premium, ask.repriced(), legacyWon);
    var terms =
        ask.accepted() == null
            ? new OwnerTerms(Ids.next().toString(), price, clock.instant().plus(VALIDITY))
            : new OwnerTerms(ask.accepted().ownerQuoteId(), price, ask.accepted().expiresAt());
    return new Offer(room.providerName(), room.roomName(), terms, premium ? DISCOUNT : null);
  }

  private static OwnerPrice price(
      Stay stay, ListedRoom room, boolean premium, boolean repriced, boolean legacyWon) {
    if (!"STAY_AVAILABILITY".equals(room.stockBasis())
        || room.availableQuantity() == null
        || room.pricePerNight() == null
        || room.pricePerNight().signum() <= 0) throw unavailable();
    if (room.availableQuantity() < stay.roomQuantity()) {
      throw new CommerceError(422, "ROOM_UNAVAILABLE", "There are not enough rooms for this stay.");
    }
    long nights = ChronoUnit.DAYS.between(stay.checkInDate(), stay.checkOutDate());
    var total =
        room.pricePerNight()
            .multiply(BigDecimal.valueOf(legacyWon ? 1400 : 100))
            .multiply(BigDecimal.valueOf(nights))
            .multiply(BigDecimal.valueOf(stay.roomQuantity()));
    if (repriced) total = total.add(BigDecimal.valueOf(legacyWon ? 20000 : 1500));
    try {
      long gross = total.longValueExact();
      if (gross > 9007199254740991L) throw unavailable();
      long discount =
          premium ? total.movePointLeft(1).setScale(0, RoundingMode.HALF_UP).longValueExact() : 0;
      return new OwnerPrice(
          Currency.getInstance(legacyWon ? "KRW" : "USD"), gross - discount, discount);
    } catch (ArithmeticException notWholeMinorUnits) {
      throw unavailable();
    }
  }
}
