package io.roomscanner.customer.reviews.adapters.out.kafka;

import io.roomscanner.customer.reviews.application.HotelReviewPages.Hotel;
import io.roomscanner.customer.reviews.application.OwnHotelRating;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/** Dormant PMS-API-19 adapter for a verified shared provider owned by this CP's squad. */
public final class PmsPartnerSummaryReader implements OwnHotelRating.Source {
  private static final Duration WAIT = Duration.ofSeconds(5);

  private final PmsRatingRequester requester;
  private final Exchange exchange;

  public PmsPartnerSummaryReader(PmsRatingRequester requester, Exchange exchange) {
    this.requester = Objects.requireNonNull(requester);
    this.exchange = Objects.requireNonNull(exchange);
  }

  @FunctionalInterface
  public interface Exchange {
    Optional<PmsRatingRequester.Reply<PmsRatingRequester.PartnerSummaries>> read(
        PmsRatingRequester.SummaryRequest request, Duration deadline);
  }

  @Override
  public Optional<OwnHotelRating.Row> read(Hotel hotel) {
    if (!hotel.sharedInPms() || !requester.owns(hotel.ownerSquad())) return Optional.empty();
    try {
      var receive =
          exchange.read(requester.ownProviderSummaries(List.of(hotel.providerId())), WAIT);
      if (receive.isEmpty()) return Optional.empty();
      return switch (receive.get()) {
        case PmsRatingRequester.Reply.Success(var page) -> {
          var matching =
              page.summaries().stream()
                  .filter(
                      summary ->
                          hotel.providerId().equals(summary.source().providerId())
                              && !requester.owns(summary.source().squad().wire())
                              && !page.missingSources().contains(summary.source()))
                  .toList();
          if (matching.size() != 1) yield Optional.empty();
          var row = matching.getFirst();
          yield Optional.of(
              new OwnHotelRating.Row(
                  row.source().squad().wire(),
                  row.overallAverage(),
                  row.reviewCount(),
                  row.asOf()));
        }
        case PmsRatingRequester.Reply.Error(var code) -> Optional.empty();
      };
    } catch (RuntimeException unavailable) {
      return Optional.empty();
    }
  }
}
