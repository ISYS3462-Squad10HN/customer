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
    var pending = shard.transaction(tx -> tx.pendingIndexChanges(limit));
    for (IndexChange change : pending) {
      // Never acknowledge before the independent index commit succeeds.
      index.accept(change);
      shard.transaction(
          tx -> {
            tx.acknowledgeIndexChange(change.reviewId(), change.revision());
            return null;
          });
    }
    return pending.size();
  }
}
