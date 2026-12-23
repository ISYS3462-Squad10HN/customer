package io.roomscanner.customer.reviews.application.port;

import io.roomscanner.customer.reviews.domain.BookingEligibilityEvidence;
import io.roomscanner.customer.reviews.domain.RatingInput;
import io.roomscanner.customer.reviews.domain.Review;
import io.roomscanner.customer.reviews.domain.ReviewEligibility;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;

/** One trusted provider shard. All session operations use the same database transaction. */
public interface ReviewShardRepository {
  record Cursor(Instant createdAt, UUID reviewId) {}

  record Page(List<Review> items, Cursor nextCursor) {
    public Page {
      items = List.copyOf(items);
    }
  }

  record IndexChange(
      UUID reviewId, UUID customerId, String providerId, Instant createdAt, int revision) {}

  <T> T transaction(Function<Session, T> action);

  interface Session {
    Optional<ReviewEligibility> eligibility(UUID orderId, boolean lock);

    /** Insert if absent, then return the locked current row. */
    ReviewEligibility initializeAndLock(BookingEligibilityEvidence evidence);

    void saveEligibility(ReviewEligibility projection);

    /** Requires the eligibility row lock. A duplicate or archived order conflicts. */
    void insert(Review review);

    Optional<Review> owned(UUID customerId, UUID reviewId, boolean lock);

    void replace(Review review);

    void archive(Review review, Instant archivedAt);

    Page listOwned(UUID customerId, Cursor cursor, int limit);

    List<RatingInput.Row> ratingRows(String providerId);

    List<IndexChange> pendingIndexChanges(int limit);

    void acknowledgeIndexChange(UUID reviewId, int revision);
  }
}
