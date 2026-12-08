package io.roomscanner.customer.reviews.domain;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Active provider review. Archived snapshots belong to a separate persistence model. */
public record Review(UUID reviewId, UUID orderId, String providerId, UUID customerId,
                     ReviewScores scores, List<FeedbackOption> feedback, String comment,
                     Instant createdAt, Instant updatedAt) {

    public Review {
        Objects.requireNonNull(reviewId, "reviewId");
        Objects.requireNonNull(orderId, "orderId");
        Objects.requireNonNull(customerId, "customerId");
        if (providerId == null || providerId.isBlank()) {
            throw new IllegalArgumentException("Provider ID is required");
        }
        Objects.requireNonNull(createdAt, "createdAt");
        Objects.requireNonNull(updatedAt, "updatedAt");
        if (updatedAt.isBefore(createdAt)) {
            throw new IllegalArgumentException("Updated time cannot precede creation");
        }
        feedback = List.copyOf(feedback);
        ReviewValidation.validate(scores, feedback, comment);
    }

    /** Ownership and eligibility checks belong to the application service before this call. */
    public Review withContent(ReviewScores nextScores, List<FeedbackOption> nextFeedback,
                              String nextComment, Instant changedAt) {
        Objects.requireNonNull(changedAt, "changedAt");
        if (changedAt.isBefore(updatedAt)) {
            throw new IllegalArgumentException("Update time cannot go backwards");
        }
        return new Review(reviewId, orderId, providerId, customerId, nextScores,
                nextFeedback, nextComment, createdAt, changedAt);
    }
}
