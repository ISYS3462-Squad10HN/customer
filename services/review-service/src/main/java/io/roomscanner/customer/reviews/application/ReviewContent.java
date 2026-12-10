package io.roomscanner.customer.reviews.application;

import io.roomscanner.customer.reviews.domain.FeedbackOption;
import io.roomscanner.customer.reviews.domain.Review;
import io.roomscanner.customer.reviews.domain.ReviewScores;
import io.roomscanner.customer.reviews.domain.ReviewValidation;
import java.nio.charset.StandardCharsets;
import java.util.List;

/** Complete resulting content; no browser-supplied provider, owner or review ID. */
public record ReviewContent(ReviewScores scores, List<FeedbackOption> feedback, String comment) {
  public ReviewContent {
    feedback = List.copyOf(feedback);
    ReviewValidation.validate(scores, feedback, comment);
    if (comment != null
        && (comment.indexOf(0) >= 0 || !StandardCharsets.UTF_8.newEncoder().canEncode(comment))) {
      throw new IllegalArgumentException("Comment must be valid UTF-8 text without NUL");
    }
  }

  public static ReviewContent from(Review review) {
    return new ReviewContent(review.scores(), review.feedback(), review.comment());
  }
}
