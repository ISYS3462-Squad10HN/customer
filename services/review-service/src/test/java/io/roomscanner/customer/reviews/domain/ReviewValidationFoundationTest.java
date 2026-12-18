package io.roomscanner.customer.reviews.domain;

import static io.roomscanner.customer.reviews.domain.FeedbackOption.*;
import static org.junit.jupiter.api.Assertions.*;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

// FOUNDATION TEST: synthetic values only; replace with equivalent coverage if reorganized.
class ReviewValidationFoundationTest {
  private static final ReviewScores SCORES = new ReviewScores(1, 4, 3, 2);

  @Test
  void catalogueHasTwoOptionsPerCategoryAndBand() {
    for (var category : RatingCategory.values()) {
      for (var band : StarBand.values()) {
        assertEquals(
            2,
            Arrays.stream(FeedbackOption.values())
                .filter(option -> option.category() == category && option.band() == band)
                .count());
      }
    }
  }

  @Test
  void acceptsZeroOneOrTwoApplicableOptionsAndRejectsInvalidCombinations() {
    assertDoesNotThrow(() -> ReviewValidation.validate(SCORES, List.of(), null));
    assertDoesNotThrow(() -> ReviewValidation.validate(SCORES, List.of(SERVICE_CONVENIENT), ""));
    assertDoesNotThrow(
        () ->
            ReviewValidation.validate(
                SCORES,
                List.of(SERVICE_CONVENIENT, SERVICE_FOOD_DELICIOUS, STAFF_POLITE, ROOM_DIRTY),
                "Good"));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            ReviewValidation.validate(
                SCORES, List.of(SERVICE_CONVENIENT, SERVICE_CONVENIENT), null));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            ReviewValidation.validate(
                SCORES, List.of(SERVICE_CONVENIENT, SERVICE_FOOD_DELICIOUS, SERVICE_SLOW), null));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            ReviewValidation.validate(
                new ReviewScores(5, null, null, null), List.of(SERVICE_CONVENIENT), null));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            ReviewValidation.validate(
                new ReviewScores(5, 3, null, null), List.of(SERVICE_CONVENIENT), null));
  }

  @Test
  void enforcesUnicodeWhitespaceWordLimitWithoutACodePointCap() {
    assertDoesNotThrow(() -> ReviewValidation.validateComment("word ".repeat(1000)));
    String longReview = String.join(" ", java.util.Collections.nCopies(1000, "accommodation"));
    assertEquals(13999, longReview.length());
    assertDoesNotThrow(() -> ReviewValidation.validateComment(longReview));
    assertThrows(
        IllegalArgumentException.class,
        () -> ReviewValidation.validateComment("word ".repeat(1001)));
    assertThrows(
        IllegalArgumentException.class,
        () -> ReviewValidation.validateComment("word\u00a0".repeat(1001)));
    assertDoesNotThrow(() -> ReviewValidation.validateComment("静かな宿".repeat(3000)));
    assertDoesNotThrow(() -> ReviewValidation.validateComment("😀".repeat(10001)));
  }

  @Test
  void editsKeepIdentityAndRevalidateFeedback() {
    var created = Instant.parse("2026-12-08T00:00:00Z");
    var options = new ArrayList<>(List.of(SERVICE_CONVENIENT));
    var review =
        new Review(
            new UUID(0, 1),
            new UUID(0, 2),
            "provider-A",
            new UUID(0, 3),
            SCORES,
            options,
            null,
            created,
            created);
    options.clear();
    assertEquals(List.of(SERVICE_CONVENIENT), review.feedback());
    assertThrows(UnsupportedOperationException.class, () -> review.feedback().clear());
    var newScores = new ReviewScores(5, 3, null, null);
    assertThrows(
        IllegalArgumentException.class,
        () -> review.withContent(newScores, review.feedback(), null, created.plusSeconds(1)));
    var edited =
        review.withContent(newScores, List.of(SERVICE_ADEQUATE), "Changed", created.plusSeconds(1));
    assertEquals(review.reviewId(), edited.reviewId());
    assertEquals(review.orderId(), edited.orderId());
    assertEquals(review.providerId(), edited.providerId());
    assertEquals(review.customerId(), edited.customerId());
    assertEquals(created, edited.createdAt());
    assertEquals(created.plusSeconds(1), edited.updatedAt());
    assertEquals(5, edited.scores().overall());
    assertThrows(
        IllegalArgumentException.class, () -> edited.withContent(SCORES, List.of(), null, created));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new Review(
                review.reviewId(),
                review.orderId(),
                " ",
                review.customerId(),
                SCORES,
                List.of(),
                null,
                created,
                created));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new Review(
                review.reviewId(),
                review.orderId(),
                review.providerId(),
                review.customerId(),
                SCORES,
                List.of(),
                null,
                created,
                created.minusSeconds(1)));
  }
}
