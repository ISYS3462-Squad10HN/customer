package io.roomscanner.customer.reviews.application;

import io.roomscanner.customer.reviews.application.port.ReviewShardRepository;
import io.roomscanner.customer.reviews.domain.BookingEligibilityEvidence;
import io.roomscanner.customer.reviews.domain.ReviewEligibility;
import java.util.Objects;

/** Receives trusted, committed Commerce evidence after the owner route is resolved. */
public final class ReviewEligibilityProjectionService {
  private final ReviewShardRepository repository;

  public ReviewEligibilityProjectionService(ReviewShardRepository repository) {
    this.repository = Objects.requireNonNull(repository);
  }

  public ReviewEligibility apply(BookingEligibilityEvidence evidence) {
    Objects.requireNonNull(evidence);
    return repository.transaction(
        tx -> {
          var current = tx.initializeAndLock(evidence);
          var next = current.apply(evidence);
          if (!next.equals(current)) {
            tx.saveEligibility(next);
          }
          return next;
        });
  }
}
