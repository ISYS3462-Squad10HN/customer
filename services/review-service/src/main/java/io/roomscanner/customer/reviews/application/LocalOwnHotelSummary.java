package io.roomscanner.customer.reviews.application;

import io.roomscanner.customer.reviews.application.HotelReviewPages.Hotel;
import java.time.Clock;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/** Reads the full active local source; it never uses the capped recent-review display cache. */
public final class LocalOwnHotelSummary implements OwnHotelRating.Source {
  private final String local;
  private final Clock clock;
  private final LocalHotelReviewReader.Sources sources;

  public LocalOwnHotelSummary(String local, Clock clock, LocalHotelReviewReader.Sources sources) {
    this.local = Objects.requireNonNull(local);
    this.clock = Objects.requireNonNull(clock);
    this.sources = Objects.requireNonNull(sources);
  }

  @Override
  public Optional<OwnHotelRating.Row> read(Hotel hotel) {
    if (!local.equals(hotel.ownerSquad())) return Optional.empty();
    try {
      var primaries = sources.verifiedPrimaries(hotel).orElseThrow();
      String provider = hotel.providerId().toString();
      var statistics =
          new ProviderRatingService(Map.of(provider, primaries))
              .statistics(java.util.List.of(provider));
      var score = statistics.getFirst().overall();
      return Optional.of(
          new OwnHotelRating.Row(local, score.average(), score.count(), clock.instant()));
    } catch (RuntimeException unavailable) {
      return Optional.empty();
    }
  }
}
