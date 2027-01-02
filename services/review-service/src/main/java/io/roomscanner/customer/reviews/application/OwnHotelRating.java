package io.roomscanner.customer.reviews.application;

import io.roomscanner.customer.reviews.application.HotelReviewPages.Hotel;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/** Own-provider rating composition (PMS Part 5 §3.4), not the foreign-provider Search rating. */
public final class OwnHotelRating {
  private static final Duration MAX_AGE = Duration.ofHours(24);

  private final String local;
  private final String partner;
  private final Clock clock;
  private final Source localSummary;
  private final Source partnerSummary;

  public OwnHotelRating(
      String local, String partner, Clock clock, Source localSummary, Source partnerSummary) {
    if (!(("SQUAD-10".equals(local) && "SQUAD-9".equals(partner))
        || ("SQUAD-9".equals(local) && "SQUAD-10".equals(partner))))
      throw new IllegalArgumentException("Expected the two participating Customer Portals");
    this.local = local;
    this.partner = partner;
    this.clock = Objects.requireNonNull(clock);
    this.localSummary = Objects.requireNonNull(localSummary);
    this.partnerSummary = Objects.requireNonNull(partnerSummary);
  }

  /** Empty means a source could not verify an authoritative summary, not a count of zero. */
  @FunctionalInterface
  public interface Source {
    Optional<Row> read(Hotel verifiedOwnHotel);
  }

  public record Row(String squad, BigDecimal overallAverage, long reviewCount, Instant asOf) {}

  public record Rating(
      BigDecimal overallAverage, BigInteger reviewCount, Instant asOf, Set<String> missingSources) {
    public Rating {
      missingSources = Set.copyOf(missingSources);
    }
  }

  public Rating read(Hotel verifiedOwnHotel) {
    if (!local.equals(verifiedOwnHotel.ownerSquad()))
      throw new IllegalArgumentException("Foreign provider rating must come from PMS Search");

    var localRow = read(localSummary, verifiedOwnHotel, local);
    var otherRow =
        verifiedOwnHotel.sharedInPms()
            ? read(partnerSummary, verifiedOwnHotel, partner)
            : Optional.<Row>empty();
    var missing = new LinkedHashSet<String>();
    if (localRow.isEmpty()) missing.add(local);
    if (verifiedOwnHotel.sharedInPms() && otherRow.isEmpty()) missing.add(partner);
    if (localRow.isEmpty() && otherRow.isEmpty()) return new Rating(null, null, null, missing);
    BigInteger count = BigInteger.ZERO;
    BigDecimal weighted = BigDecimal.ZERO;
    Instant oldest = null;
    for (Row row : java.util.stream.Stream.concat(localRow.stream(), otherRow.stream()).toList()) {
      count = count.add(BigInteger.valueOf(row.reviewCount()));
      if (row.reviewCount() > 0) {
        // The local source's current average is rounded once before it enters cross-CP weighting.
        var average = row.overallAverage().setScale(1, RoundingMode.HALF_UP);
        weighted = weighted.add(average.multiply(BigDecimal.valueOf(row.reviewCount())));
      }
      if (oldest == null || row.asOf().isBefore(oldest)) oldest = row.asOf();
    }
    var average =
        count.signum() == 0
            ? null
            : weighted.divide(new BigDecimal(count), 1, RoundingMode.HALF_UP);
    return new Rating(average, count, oldest, missing);
  }

  private Optional<Row> read(Source source, Hotel hotel, String squad) {
    try {
      var observed = source.read(hotel);
      var now = clock.instant();
      return observed.filter(
          row ->
              (squad.equals(row.squad())
                  && row.reviewCount() >= 0
                  && row.asOf() != null
                  && !row.asOf().isAfter(now)
                  && !row.asOf().isBefore(now.minus(MAX_AGE))
                  && (row.reviewCount() == 0
                      ? row.overallAverage() == null
                      : row.overallAverage() != null
                          && row.overallAverage().compareTo(BigDecimal.ONE) >= 0
                          && row.overallAverage().compareTo(BigDecimal.valueOf(5)) <= 0)));
    } catch (RuntimeException unavailable) {
      return Optional.empty();
    }
  }
}
