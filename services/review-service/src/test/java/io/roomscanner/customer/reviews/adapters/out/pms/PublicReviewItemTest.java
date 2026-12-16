package io.roomscanner.customer.reviews.adapters.out.pms;

import static org.junit.jupiter.api.Assertions.*;

import io.roomscanner.customer.reviews.domain.RatingCategory;
import io.roomscanner.customer.reviews.domain.ReviewScores;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class PublicReviewItemTest {
  private final JsonMapper json = JsonMapper.builder().build();

  @Test
  void emitsOnlyPublicFieldsAndKeepsOverallIndependent() {
    var item =
        PublicReviewItem.fromPublicFields(
            new ReviewScores(1, 5, 5, 4), "Quiet room", "A.", Instant.parse("2026-12-16T09:00:00Z"));
    assertEquals(
        json.readTree(
            """
            {"overall":1,"subcategoryScores":{"SERVICE":5,"FRIENDLINESS":5,"ROOM":4},
             "comment":"Quiet room","reviewerName":"A.","createdAt":"2026-12-16T09:00:00Z"}
            """),
        json.readTree(json.writeValueAsString(item)));
  }

  @Test
  void omitsAbsentCategoriesAndKeepsLegacyScoresNull() {
    var partial =
        PublicReviewItem.fromPublicFields(new ReviewScores(3, null, 4, null), null, "B.", Instant.EPOCH);
    assertEquals(Map.of(RatingCategory.FRIENDLINESS, 4), partial.subcategoryScores());
    var legacy =
        PublicReviewItem.fromPublicFields(
            new ReviewScores(5, null, null, null), "Great", "C.", Instant.EPOCH);
    assertTrue(json.readTree(json.writeValueAsString(legacy)).path("subcategoryScores").isNull());
    assertThrows(
        IllegalArgumentException.class,
        () -> new PublicReviewItem(4, Map.of(RatingCategory.ROOM, 0), null, "D.", Instant.EPOCH));
  }
}
