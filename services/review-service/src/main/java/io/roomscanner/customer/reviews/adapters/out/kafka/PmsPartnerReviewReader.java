package io.roomscanner.customer.reviews.adapters.out.kafka;

import io.roomscanner.customer.reviews.application.HotelReviewPages;
import io.roomscanner.customer.reviews.application.HotelReviewPages.Hotel;
import io.roomscanner.customer.reviews.application.HotelReviewPages.Item;
import io.roomscanner.customer.reviews.application.HotelReviewPages.Position;
import io.roomscanner.customer.reviews.application.HotelReviewPages.Preset;
import io.roomscanner.customer.reviews.application.HotelReviewPages.Result;
import io.roomscanner.customer.reviews.application.HotelReviewPages.Status;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Collectors;

/** Dormant PMS-API-20 reader. Only the configured other source is asked. */
public final class PmsPartnerReviewReader implements HotelReviewPages.Reader {
  private static final Duration WAIT = Duration.ofSeconds(10);

  private final PmsRatingRequester requester;
  private final PmsRatingRequester.Squad partner;
  private final Exchange exchange;
  private final HotelReviewPages.PublicReviewIds publicIds;

  public PmsPartnerReviewReader(
      PmsRatingRequester requester,
      PmsRatingRequester.Squad partner,
      Exchange exchange,
      HotelReviewPages.PublicReviewIds publicIds) {
    this.requester = Objects.requireNonNull(requester);
    this.partner = Objects.requireNonNull(partner);
    this.exchange = Objects.requireNonNull(exchange);
    this.publicIds = Objects.requireNonNull(publicIds);
  }

  /**
   * Future gated broker worker must dispatch the request, inspect frames with Request.accept, and
   * return a single in-deadline accepted reply. It can stop after the first attempt for this
   * interactive read. Absence means unavailable, never an empty source.
   */
  @FunctionalInterface
  public interface Exchange {
    Optional<PmsRatingRequester.Reply<PmsRatingRequester.Page>> read(
        PmsRatingRequester.ReviewRequest request, Duration deadline);
  }

  private record After(PmsRatingRequester.Continuation cursor) implements Position {
    @Override
    public int retainedBytes() {
      return cursor.retainedBytes();
    }
  }

  @Override
  public Result read(Hotel hotel, int limit, Position after) {
    if (!hotel.sharedInPms()) return Result.refusal(Status.NOT_SHARED);
    if (after != null && !(after instanceof After)) return Result.refusal(Status.INVALID_CURSOR);
    try {
      var request =
          requester.partnerReviews(
              hotel.providerId(),
              partner,
              limit,
              after instanceof After continuation ? continuation.cursor() : null);
      var received = exchange.read(request, WAIT);
      if (received.isEmpty()) return Result.refusal(Status.UNAVAILABLE);
      return switch (received.get()) {
        case PmsRatingRequester.Reply.Success(var page) ->
            new Result(
                Status.AVAILABLE,
                page.items().stream().map(row -> item(hotel, row)).toList(),
                page.next() == null ? null : new After(page.next()));
        case PmsRatingRequester.Reply.Error(var code) ->
            Result.refusal(
                switch (code) {
                  case INVALID_CURSOR -> Status.INVALID_CURSOR;
                  case PROVIDER_NOT_FOUND -> Status.NOT_SHARED;
                  case INVALID_REQUEST, RATING_SOURCE_UNAVAILABLE, RATING_UNAVAILABLE ->
                      Status.UNAVAILABLE;
                });
      };
    } catch (RuntimeException unavailable) {
      return Result.refusal(Status.UNAVAILABLE);
    }
  }

  private Item item(Hotel hotel, PmsRatingRequester.Review review) {
    var publicId =
        publicIds.resolve(hotel, HotelReviewPages.Source.PARTNER, review.reviewId()).orElseThrow();
    Map<String, Integer> scores =
        review.subcategoryScores().entrySet().stream()
            .collect(Collectors.toUnmodifiableMap(e -> e.getKey().name(), Map.Entry::getValue));
    List<Preset> labels =
        review.presetFeedback().stream()
            .map(preset -> new Preset(preset.subcategory().name(), preset.label()))
            .toList();
    return new Item(
        publicId,
        review.reviewerName(),
        review.overall(),
        review.createdAt().toString(),
        review.updatedAt().toString(),
        review.comment(),
        scores.isEmpty() ? null : scores,
        labels);
  }
}
