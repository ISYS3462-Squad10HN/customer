package io.roomscanner.customer.reviews.application;

import static io.roomscanner.customer.reviews.domain.FeedbackOption.*;
import static org.junit.jupiter.api.Assertions.*;

import io.roomscanner.customer.reviews.domain.FeedbackOption;
import io.roomscanner.customer.reviews.domain.RatingCategory;
import io.roomscanner.customer.reviews.domain.Review;
import io.roomscanner.customer.reviews.domain.ReviewScores;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

// FOUNDATION TEST: synthetic active rows; no database, cache or partner evidence.
class RatingCalculatorFoundationTest {
  private final RatingCalculator calculator = new RatingCalculator();
  private static final Instant START = Instant.parse("2026-12-08T00:00:00Z");
  private static final String PROVIDER = "provider-A";

  @Test
  void fullStatisticsUseIndependentScoresAndCorrectBandDenominators() {
    var rows =
        List.of(
            review(1, new ReviewScores(1, 4, null, 5), SERVICE_CONVENIENT, SERVICE_FOOD_DELICIOUS),
            review(2, new ReviewScores(5, 5, 3, null), SERVICE_CONVENIENT),
            review(3, new ReviewScores(4, 2, null, null), SERVICE_SLOW),
            review(4, new ReviewScores(5, null, 4, null)));
    var result = calculator.calculate(PROVIDER, rows);
    assertEquals(PROVIDER, result.providerId());
    assertEquals(new RatingCalculator.Score(4, decimal("3.8")), result.overall());
    var service = result.subcategories().get(RatingCategory.SERVICE);
    assertEquals(new RatingCalculator.Score(3, decimal("3.7")), service.score());
    assertEquals(
        new RatingCalculator.Preset(SERVICE_CONVENIENT, 2, 2, decimal("100.0")),
        preset(service, SERVICE_CONVENIENT));
    assertEquals(
        new RatingCalculator.Preset(SERVICE_FOOD_DELICIOUS, 1, 2, decimal("50.0")),
        preset(service, SERVICE_FOOD_DELICIOUS));
    assertEquals(
        new RatingCalculator.Preset(SERVICE_SLOW, 1, 1, decimal("100.0")),
        preset(service, SERVICE_SLOW));
    assertEquals(
        new RatingCalculator.Preset(SERVICE_ADEQUATE, 0, 0, decimal("0.0")),
        preset(service, SERVICE_ADEQUATE));
    assertEquals(
        new RatingCalculator.Score(2, decimal("3.5")),
        result.subcategories().get(RatingCategory.FRIENDLINESS).score());
    assertEquals(
        new RatingCalculator.Score(1, decimal("5.0")),
        result.subcategories().get(RatingCategory.ROOM).score());
  }

  @Test
  void roundsPresetPercentageToOneDecimal() {
    var result =
        calculator.calculate(
            PROVIDER,
            List.of(
                review(1, new ReviewScores(4, 4, null, null), SERVICE_CONVENIENT),
                review(2, new ReviewScores(4, 4, null, null)),
                review(3, new ReviewScores(4, 5, null, null))));
    var service = result.subcategories().get(RatingCategory.SERVICE);
    assertEquals(decimal("33.3"), preset(service, SERVICE_CONVENIENT).percentage());
    assertEquals(
        new RatingCalculator.Score(0, null),
        result.subcategories().get(RatingCategory.ROOM).score());
  }

  @Test
  void successfulEmptyReadIsNotAZeroRatingAndWrongProviderIsRejected() {
    var empty = calculator.calculate(PROVIDER, List.of());
    assertEquals(new RatingCalculator.Score(0, null), empty.overall());
    assertTrue(empty.subcategories().isEmpty());
    var other = review(1, new ReviewScores(4, null, null, null));
    assertThrows(
        IllegalArgumentException.class, () -> calculator.calculate("provider-B", List.of(other)));
    assertThrows(IllegalArgumentException.class, () -> calculator.calculate(" ", List.of()));
    assertThrows(NullPointerException.class, () -> calculator.calculate(PROVIDER, null));
    // Failed reads propagate rather than produce empty statistics.
    Iterable<Review> failedRead =
        () -> {
          throw new IllegalStateException("synthetic shard failure");
        };
    assertThrows(IllegalStateException.class, () -> calculator.calculate(PROVIDER, failedRead));
  }

  @Test
  void recalculationUsesEditedStateAndExcludesRowsRemovedFromActiveStorage() {
    var first = review(1, new ReviewScores(1, 2, null, null), SERVICE_SLOW);
    var second = review(2, new ReviewScores(5, 5, null, null), SERVICE_CONVENIENT);
    assertEquals(
        decimal("3.0"), calculator.calculate(PROVIDER, List.of(first, second)).overall().average());
    var edited =
        first.withContent(
            new ReviewScores(4, 4, null, null),
            List.of(SERVICE_CONVENIENT),
            null,
            first.updatedAt().plusSeconds(1));
    assertEquals(
        decimal("4.5"),
        calculator.calculate(PROVIDER, List.of(edited, second)).overall().average());
    var afterArchive = calculator.calculate(PROVIDER, List.of(edited));
    assertEquals(new RatingCalculator.Score(1, decimal("4.0")), afterArchive.overall());
  }

  @Test
  void recentAveragesUseAtMostOneHundredRowsWithoutChangingFullStatistics() {
    var rows = new ArrayList<Review>();
    for (int i = 1; i <= 105; i++) {
      if (i <= 5) {
        rows.add(review(i, new ReviewScores(1, 1, 1, 1), SERVICE_SLOW));
      } else if (i <= 55) {
        rows.add(review(i, new ReviewScores(5, 4, null, 3), SERVICE_CONVENIENT));
      } else {
        rows.add(review(i, new ReviewScores(5, 4, null, 3)));
      }
    }
    Collections.reverse(rows);
    var recent = calculator.calculateRecentAverages(PROVIDER, rows, 100);
    assertEquals(new RatingCalculator.Score(100, decimal("5.0")), recent.overall());
    assertEquals(
        new RatingCalculator.Score(100, decimal("4.0")),
        recent.subcategories().get(RatingCategory.SERVICE));
    assertEquals(
        new RatingCalculator.Score(0, null),
        recent.subcategories().get(RatingCategory.FRIENDLINESS));
    assertEquals(
        new RatingCalculator.Score(100, decimal("3.0")),
        recent.subcategories().get(RatingCategory.ROOM));
    // Expected full PP statistics: the older five rows must not disappear from a reply.
    var full = calculator.calculate(PROVIDER, rows);
    assertEquals(new RatingCalculator.Score(105, decimal("4.8")), full.overall());
    var service = full.subcategories().get(RatingCategory.SERVICE);
    assertEquals(new RatingCalculator.Score(105, decimal("3.9")), service.score());
    assertEquals(
        new RatingCalculator.Score(5, decimal("1.0")),
        full.subcategories().get(RatingCategory.FRIENDLINESS).score());
    assertEquals(
        new RatingCalculator.Score(105, decimal("2.9")),
        full.subcategories().get(RatingCategory.ROOM).score());
    assertEquals(
        new RatingCalculator.Preset(SERVICE_SLOW, 5, 5, decimal("100.0")),
        preset(service, SERVICE_SLOW));
    assertEquals(
        new RatingCalculator.Preset(SERVICE_CONVENIENT, 50, 100, decimal("50.0")),
        preset(service, SERVICE_CONVENIENT));
    assertEquals(2, calculator.calculateRecentAverages(PROVIDER, rows, 2).overall().count());
    assertEquals(
        new RatingCalculator.Score(0, null),
        calculator.calculateRecentAverages(PROVIDER, List.of(), 100).overall());
    assertEquals(
        1,
        calculator
            .calculateRecentAverages(PROVIDER, List.of(rows.getFirst()), 100)
            .overall()
            .count());
    assertThrows(
        IllegalArgumentException.class,
        () -> calculator.calculateRecentAverages(PROVIDER, rows, 101));
    assertThrows(
        IllegalArgumentException.class,
        () -> calculator.calculateRecentAverages(PROVIDER, rows, 0));
    assertThrows(
        IllegalArgumentException.class,
        () -> calculator.calculateRecentAverages("provider-B", rows, 100));
  }

  @Test
  void identicalCreationTimesHaveDeterministicTieBreak() {
    var first = review(1, new ReviewScores(1, null, null, null));
    var second =
        new Review(
            new UUID(0, 2),
            new UUID(1, 2),
            PROVIDER,
            new UUID(2, 2),
            new ReviewScores(5, null, null, null),
            List.of(),
            null,
            first.createdAt(),
            first.createdAt());
    assertEquals(
        decimal("5.0"),
        calculator
            .calculateRecentAverages(PROVIDER, List.of(second, first), 1)
            .overall()
            .average());
    assertEquals(
        decimal("5.0"),
        calculator
            .calculateRecentAverages(PROVIDER, List.of(first, second), 1)
            .overall()
            .average());
  }

  private static RatingCalculator.Preset preset(
      RatingCalculator.Subcategory category, FeedbackOption option) {
    return category.presets().stream()
        .filter(preset -> preset.option() == option)
        .findFirst()
        .orElseThrow();
  }

  private static Review review(int id, ReviewScores scores, FeedbackOption... options) {
    var time = START.plusSeconds(id);
    return new Review(
        new UUID(0, id),
        new UUID(1, id),
        PROVIDER,
        new UUID(2, id),
        scores,
        List.of(options),
        null,
        time,
        time);
  }

  private static BigDecimal decimal(String value) {
    return new BigDecimal(value);
  }
}
