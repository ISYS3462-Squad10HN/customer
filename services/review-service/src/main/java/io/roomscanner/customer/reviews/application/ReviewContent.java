package io.roomscanner.customer.reviews.application;

import io.roomscanner.customer.reviews.domain.FeedbackOption;
import io.roomscanner.customer.reviews.domain.Review;
import io.roomscanner.customer.reviews.domain.ReviewScores;
import io.roomscanner.customer.reviews.domain.ReviewValidation;
import java.util.List;

/** Complete resulting content; no browser-supplied provider, owner or review ID. */
public record ReviewContent(ReviewScores scores, List<FeedbackOption> feedback, String comment) {
  public ReviewContent {
    feedback = List.copyOf(feedback);
    ReviewValidation.validate(scores, feedback, comment);
  }

  public static ReviewContent from(Review review) {
    return new ReviewContent(review.scores(), review.feedback(), review.comment());
  }
}
