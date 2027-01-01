package io.roomscanner.customer.discovery.fixtures;

import io.roomscanner.customer.discovery.application.SearchProviders.RoomType;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;

/** The synthetic price of one stay, or the reason it cannot be sold. */
record FixtureQuote(Hotel hotel, Terms terms, String errorCode) {
  private static final Duration VALIDITY = Duration.ofMinutes(10);
  private static final String PREMIUM = "PREMIUM";
  private static final DiscountPolicy PREMIUM_OFFER =
      new DiscountPolicy(
          "fixture-premium-10", "Premium Stay 10% Off", BigDecimal.valueOf(10), PREMIUM);

  record DiscountPolicy(
      String policyId,
      String packageName,
      BigDecimal discountPercentage,
      String eligibleMembership) {}

  /** The names a customer sees. */
  record Hotel(String providerName, String roomName) {}

  record Terms(
      String quoteId,
      long amountMinor,
      String currency,
      String discountId,
      long discountMinor,
      Instant expiresAt) {}

  record Request(
      String originSquadId,
      String orderId,
      String providerId,
      String roomId,
      LocalDate checkInDate,
      LocalDate checkOutDate,
      Integer roomQuantity,
      Integer adults,
      Integer children,
      String membershipTier,
      Instant membershipValidUntil) {
    private boolean isValid(Instant at) {
      return originSquadId != null
          && providerId != null
          && roomId != null
          && checkInDate != null
          && checkOutDate != null
          && checkOutDate.isAfter(checkInDate)
          && adults != null
          && adults >= 1
          && children != null
          && children >= 0
          && roomQuantity != null
          && roomQuantity >= 1
          && roomQuantity <= (long) adults + children
          && ("STANDARD".equals(membershipTier)
              || (PREMIUM.equals(membershipTier)
                  && membershipValidUntil != null
                  && membershipValidUntil.isAfter(at)));
    }
  }

  private record Offer(FixtureMarkets market, Hotel hotel, FixtureRoomList.RoomListing room) {}

  /** Null for a bunk room, so a hostel shows rooms with and without an offer. */
  static DiscountPolicy discountPolicy(RoomType roomType) {
    return roomType == RoomType.BUNK_BED ? null : PREMIUM_OFFER;
  }

  static FixtureQuote price(Request request, Instant at, boolean beforeUsdCutover) {
    if (!request.isValid(at)) return new FixtureQuote(null, null, "ERR_INVALID_REQUEST");
    // The day of the request, not today: an old quote must not change when it is read again.
    var day = LocalDate.ofInstant(at, ZoneId.of("Asia/Tokyo"));
    var offer =
        TestingCatalogue.withinFixtureWindow(request.checkInDate(), request.checkOutDate(), day)
            ? find(request)
            : null;
    if (offer == null || offer.room().availableQuantity() < request.roomQuantity())
      return new FixtureQuote(null, null, "ERR_ROOM_UNAVAILABLE");
    return new FixtureQuote(offer.hotel(), terms(request, offer, at, beforeUsdCutover), null);
  }

  private static Offer find(Request request) {
    for (var market : TestingCatalogue.marketsForProvider(request.providerId())) {
      for (var provider :
          FixtureDiscoveryApplication.providers(
              market, request.checkInDate(), request.checkOutDate())) {
        if (!provider.id().equalsIgnoreCase(request.providerId())) continue;
        for (var room : provider.rooms()) {
          var listing = FixtureRoomList.project(market.code(), provider.id(), room, true, true);
          if (listing.roomId().equalsIgnoreCase(request.roomId()))
            return new Offer(market, new Hotel(provider.name(), listing.roomName()), listing);
        }
      }
    }
    return null;
  }

  /**
   * New quotes use the listed USD rate. Only retained pre-cutover Korean quotes use old won terms.
   */
  private static Terms terms(Request request, Offer offer, Instant at, boolean beforeUsdCutover) {
    boolean koreanMarket = offer.market().code().startsWith("KR-");
    boolean legacyWon = beforeUsdCutover && koreanMarket;
    long nights = ChronoUnit.DAYS.between(request.checkInDate(), request.checkOutDate());
    long gross =
        offer
            .room()
            .pricePerNight()
            .multiply(BigDecimal.valueOf(legacyWon ? 1400 : 100))
            .multiply(BigDecimal.valueOf(nights))
            .multiply(BigDecimal.valueOf(request.roomQuantity()))
            .longValueExact();
    var policy =
        PREMIUM.equals(request.membershipTier()) ? discountPolicy(offer.room().roomType()) : null;
    long discount =
        policy == null
            ? 0
            : policy
                .discountPercentage()
                .movePointLeft(2)
                .multiply(BigDecimal.valueOf(gross))
                .setScale(0, RoundingMode.HALF_UP)
                .longValueExact();
    return new Terms(
        FixtureBooking.stableId(
            koreanMarket && !legacyWon ? "quote-usd" : "quote", request.orderId(), 0),
        gross - discount,
        legacyWon ? "KRW" : "USD",
        policy == null ? null : policy.policyId(),
        discount,
        at.plus(VALIDITY));
  }
}
