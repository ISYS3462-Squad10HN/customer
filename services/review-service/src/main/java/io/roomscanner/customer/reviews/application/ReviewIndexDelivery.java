package io.roomscanner.customer.reviews.application;

import io.roomscanner.customer.reviews.application.port.ReviewShardRepository;
import io.roomscanner.customer.reviews.application.port.ReviewShardRepository.IndexChange;
import java.util.Objects;
import java.util.function.Consumer;

/** One bounded delivery batch; scheduling and cross-shard completeness are integration work. */
public final class ReviewIndexDelivery {
  private final ReviewShardRepository shard;
  private final Consumer<IndexChange> index;

  public ReviewIndexDelivery(ReviewShardRepository shard, Consumer<IndexChange> index) {
    this.shard = Objects.requireNonNull(shard);
    this.index = Objects.requireNonNull(index);
  }

  public int deliver(int limit) {
    requireActive();
    var pending = shard.transaction(tx -> tx.pendingIndexChanges(limit));
    ReviewFailure firstFailure = null;
    for (IndexChange change : pending) {
      requireActive();
      try {
        // Never acknowledge before the independent index commit succeeds.
        index.accept(change);
        requireActive();
        shard.transaction(
            tx -> {
              tx.acknowledgeIndexChange(change.reviewId(), change.revision());
              return null;
            });
      } catch (ReviewFailure failure) {
        if (Thread.currentThread().isInterrupted()) throw failure;
        // Leave the failed revision pending, but allow independent entries in
        // this bounded batch to progress. Surface the failure to the scheduler.
        if (firstFailure == null) firstFailure = failure;
        else if (firstFailure != failure) firstFailure.addSuppressed(failure);
      }
    }
    if (firstFailure != null) throw firstFailure;
    return pending.size();
  }

  private static void requireActive() {
    if (Thread.currentThread().isInterrupted())
      throw new ReviewFailure(ReviewFailure.Kind.UNAVAILABLE);
  }
}
