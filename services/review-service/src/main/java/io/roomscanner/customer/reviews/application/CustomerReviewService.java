package io.roomscanner.customer.reviews.application;

import io.roomscanner.customer.reviews.application.ReviewFailure.Kind;
import io.roomscanner.customer.reviews.application.port.ReviewEligibilityAvailability;
import io.roomscanner.customer.reviews.application.port.ReviewShardRepository;
import io.roomscanner.customer.reviews.application.port.ReviewShardRepository.Cursor;
import io.roomscanner.customer.reviews.application.port.ReviewShardRepository.Page;
import io.roomscanner.customer.reviews.domain.Review;
import io.roomscanner.customer.reviews.domain.ReviewEligibility;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;

/** Customer use cases on the trusted order/review shard. Never accept a browser shard key. */
public final class CustomerReviewService {
  private final ReviewShardRepository repository;
  private final Clock clock;
  private final Supplier<UUID> reviewIds;
  private final ReviewEligibilityAvailability availability;

  public CustomerReviewService(
      ReviewShardRepository repository, Clock clock, Supplier<UUID> reviewIds) {
    this(repository, clock, reviewIds, () -> true);
  }

  public CustomerReviewService(
      ReviewShardRepository repository,
      Clock clock,
      Supplier<UUID> reviewIds,
      ReviewEligibilityAvailability availability) {
    this.repository = Objects.requireNonNull(repository);
    this.clock = Objects.requireNonNull(clock);
    this.reviewIds = Objects.requireNonNull(reviewIds);
    this.availability = Objects.requireNonNull(availability);
  }

  public Review create(UUID customerId, UUID orderId, ReviewContent content) {
    requireCustomer(customerId);
    Objects.requireNonNull(orderId);
    Objects.requireNonNull(content);
    requireEvidenceAvailable();
    // Fast rejection only. This read cannot authorize the later insert.
    var initial = repository.transaction(tx -> tx.eligibility(orderId, false));
    requireEligible(orderId, customerId, initial, clock.instant());
    return repository.transaction(
        tx -> {
          var current = tx.eligibility(orderId, true);
          requireEvidenceAvailable();
          requireEligible(orderId, customerId, current, clock.instant());
          // Use only current locked evidence, including its authoritative provider.
          var evidence = current.orElseThrow().evidence();
          var now = timestamp();
          var review =
              new Review(
                  reviewIds.get(),
                  orderId,
                  evidence.providerId(),
                  customerId,
                  content.scores(),
                  content.feedback(),
                  content.comment(),
                  now,
                  now);
          tx.insert(review);
          return review;
        });
  }

  public Review get(UUID customerId, UUID reviewId) {
    requireCustomer(customerId);
    return repository.transaction(tx -> requireOwned(tx.owned(customerId, reviewId, false)));
  }

  public Page list(UUID customerId, Cursor cursor, int limit) {
    requireCustomer(customerId);
    if (limit < 1 || limit > 50) {
      throw new IllegalArgumentException("Page limit must be between 1 and 50");
    }
    return repository.transaction(tx -> tx.listOwned(customerId, cursor, limit));
  }

  /** Apply the merge patch to the locked, current content. */
  public Review edit(UUID customerId, UUID reviewId, UnaryOperator<ReviewContent> patch) {
    requireCustomer(customerId);
    Objects.requireNonNull(patch);
    return repository.transaction(
        tx -> {
          var existing = requireOwned(tx.owned(customerId, reviewId, true));
          var content = Objects.requireNonNull(patch.apply(ReviewContent.from(existing)));
          var changedAt = notBefore(timestamp(), existing.updatedAt());
          var updated =
              existing.withContent(
                  content.scores(), content.feedback(), content.comment(), changedAt);
          tx.replace(updated);
          return updated;
        });
  }

  public void delete(UUID customerId, UUID reviewId) {
    requireCustomer(customerId);
    repository.transaction(
        tx -> {
          // Match create/projection lock order: eligibility first, then active review.
          // Otherwise an insert could race the archive/delete and miss its tombstone.
          var observed = requireOwned(tx.owned(customerId, reviewId, false));
          if (tx.eligibility(observed.orderId(), true).isEmpty()) {
            throw new ReviewFailure(Kind.UNAVAILABLE);
          }
          var existing = requireOwned(tx.owned(customerId, reviewId, true));
          tx.archive(existing, notBefore(timestamp(), existing.updatedAt()));
          return null;
        });
  }

  private void requireEvidenceAvailable() {
    if (!availability.available()) throw ReviewFailure.eligibilityUnavailable();
  }

  private Instant timestamp() {
    // PostgreSQL timestamptz stores microseconds; return exactly the persisted precision.
    return clock.instant().truncatedTo(ChronoUnit.MICROS);
  }

  private static Instant notBefore(Instant candidate, Instant previous) {
    return candidate.isBefore(previous) ? previous : candidate;
  }

  private static void requireCustomer(UUID customerId) {
    if (customerId == null) {
      throw new ReviewFailure(Kind.UNAUTHENTICATED);
    }
  }

  private static Review requireOwned(Optional<Review> review) {
    return review.orElseThrow(() -> new ReviewFailure(Kind.NOT_FOUND));
  }

  private static void requireEligible(
      UUID orderId, UUID customerId, Optional<ReviewEligibility> current, Instant now) {
    switch (ReviewEligibility.evaluate(orderId, customerId, current, now)) {
      case ELIGIBLE -> {}
      // An unproven owner cannot tell a foreign booking from a missing projection.
      // Both are known refusals before mutation; keep owner-only decisions below.
      case UNAUTHORIZED, UNAVAILABLE -> throw ReviewFailure.eligibilityUnavailable();
      case TOO_EARLY ->
          throw ReviewFailure.tooEarly(current.orElseThrow().evidence().eligibleFrom());
      case NOT_CONFIRMED, REVOKED -> throw new ReviewFailure(Kind.INELIGIBLE);
    }
  }
}
