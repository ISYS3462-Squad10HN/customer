package io.roomscanner.customer.reviews.adapters.out.pms;

import io.roomscanner.customer.reviews.domain.RatingCategory;
import io.roomscanner.customer.reviews.domain.ReviewScores;
import java.time.Instant;
import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;

/**
 * Candidate item for a CP-to-CP public review page. No Kafka binding. The caller must establish
 * publication eligibility and supply only the public text and display name, never booking fields.
 */
public record PublicReviewItem(
    int overall,
    Map<RatingCategory, Integer> subcategoryScores,
    String comment,
    String reviewerName,
    Instant createdAt) {

  public PublicReviewItem {
    Objects.requireNonNull(createdAt, "createdAt");
    subcategoryScores =
        subcategoryScores == null || subcategoryScores.isEmpty()
            ? null
            : Map.copyOf(subcategoryScores);
    // Keep the same score constraints even when decoding a partner item.
    new ReviewScores(
        overall,
        score(subcategoryScores, RatingCategory.SERVICE),
        score(subcategoryScores, RatingCategory.FRIENDLINESS),
        score(subcategoryScores, RatingCategory.ROOM));
  }

  private static Integer score(Map<RatingCategory, Integer> scores, RatingCategory category) {
    return scores == null ? null : scores.get(category);
  }

  public static PublicReviewItem fromPublicFields(
      ReviewScores scores, String publicComment, String publicName, Instant createdAt) {
    var present = new EnumMap<RatingCategory, Integer>(RatingCategory.class);
    for (var category : RatingCategory.values()) {
      Integer value = scores.score(category);
      if (value != null) present.put(category, value);
    }
    return new PublicReviewItem(scores.overall(), present, publicComment, publicName, createdAt);
  }
}
