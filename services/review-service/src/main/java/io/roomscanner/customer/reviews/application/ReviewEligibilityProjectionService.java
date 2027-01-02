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
    return apply(evidence, false);
  }

  /** Persist an identity disagreement instead of continuing to authorize from an old snapshot. */
  public ReviewEligibility applyTrusted(BookingEligibilityEvidence evidence) {
    return apply(evidence, true);
  }

  private ReviewEligibility apply(BookingEligibilityEvidence evidence, boolean quarantineMismatch) {
    Objects.requireNonNull(evidence);
    return repository.transaction(
        tx -> {
          var current = tx.initializeAndLock(evidence);
          var existing = current.evidence();
          var next =
              quarantineMismatch
                      && (!existing.customerId().equals(evidence.customerId())
                          || !existing.providerId().equals(evidence.providerId()))
                  ? new ReviewEligibility(
                      existing,
                      true,
                      Math.max(current.highestObservedRevision(), evidence.appliedRevision()))
                  : current.apply(evidence);
          if (!next.equals(current)) {
            tx.saveEligibility(next);
          }
          return next;
        });
  }
}
