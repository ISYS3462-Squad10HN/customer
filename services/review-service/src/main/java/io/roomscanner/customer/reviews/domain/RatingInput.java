package io.roomscanner.customer.reviews.domain;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** The active review fields used to calculate provider statistics. */
public interface RatingInput {
  UUID reviewId();

  String providerId();

  ReviewScores scores();

  List<FeedbackOption> feedback();

  record Row(UUID reviewId, String providerId, ReviewScores scores, List<FeedbackOption> feedback)
      implements RatingInput {
    public Row {
      Objects.requireNonNull(reviewId, "reviewId");
      if (providerId == null || providerId.isBlank()) {
        throw new IllegalArgumentException("Provider ID is required");
      }
      feedback = List.copyOf(feedback);
      ReviewValidation.validate(scores, feedback, null);
    }
  }
}
