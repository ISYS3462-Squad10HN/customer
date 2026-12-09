package io.roomscanner.customer.reviews.application;

import io.roomscanner.customer.reviews.domain.FeedbackOption;
import io.roomscanner.customer.reviews.domain.RatingCategory;
import io.roomscanner.customer.reviews.domain.Review;
import io.roomscanner.customer.reviews.domain.StarBand;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Arrays;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.PriorityQueue;

/** Pure calculation over a successful, distinct active-review read for one provider. */
public final class RatingCalculator {
    public static final int MAX_AVERAGE_SAMPLE = 100;
    private static final Comparator<Review> BY_CREATION = Comparator.comparing(Review::createdAt)
            .thenComparing(Review::reviewId);
    private static final RatingCategory[] CATEGORIES = RatingCategory.values();
    private static final FeedbackOption[] OPTIONS = FeedbackOption.values();

    public record Score(long count, BigDecimal average) {}
    public record Preset(FeedbackOption option, long selectionCount, long denominator,
                         BigDecimal percentage) {}
    public record Subcategory(Score score, List<Preset> presets) {
        public Subcategory {
            presets = List.copyOf(presets);
        }
    }
    public record Statistics(String providerId, Score overall, Map<RatingCategory, Subcategory> subcategories) {
        public Statistics {
            subcategories = Map.copyOf(subcategories);
        }
    }

    /** Only aggregate averages and their sample sizes; no individual review data. */
    public record Averages(Score overall, Map<RatingCategory, Score> subcategories) {
        public Averages {
            subcategories = Map.copyOf(subcategories);
        }
    }

    /** Pinned PP contract: all active reviews contribute to counts, averages and percentages. */
    public Statistics calculate(String providerId, Iterable<Review> activeReviews) {
        requireProvider(providerId);
        Objects.requireNonNull(activeReviews, "activeReviews");
        var totals = new Totals();
        var bandCounts = new long[CATEGORIES.length][StarBand.values().length];
        var selections = new long[OPTIONS.length];

        for (Review review : activeReviews) {
            requireScope(providerId, review);
            totals.add(review);
            for (RatingCategory category : CATEGORIES) {
                Integer score = review.scores().score(category);
                if (score != null) {
                    bandCounts[category.ordinal()][StarBand.fromScore(score).ordinal()]++;
                }
            }
            for (FeedbackOption option : review.feedback()) {
                selections[option.ordinal()]++;
            }
        }
        var subcategories = new EnumMap<RatingCategory, Subcategory>(RatingCategory.class);
        if (totals.overallCount != 0) {
            for (RatingCategory category : CATEGORIES) {
                var presets = Arrays.stream(OPTIONS).filter(option -> option.category() == category)
                        .map(option -> {
                            long denominator = bandCounts[category.ordinal()][option.band().ordinal()];
                            long count = selections[option.ordinal()];
                            return new Preset(option, count, denominator, denominator == 0
                                    ? BigDecimal.ZERO.setScale(1)
                                    : BigDecimal.valueOf(count).multiply(BigDecimal.valueOf(100))
                                            .divide(BigDecimal.valueOf(denominator), 1, RoundingMode.HALF_UP));
                        }).toList();
                subcategories.put(category, new Subcategory(totals.categoryScore(category), presets));
            }
        }
        return new Statistics(providerId, totals.overallScore(), subcategories);
    }

    /**
     * Proposed display/cache calculation. The latest active reviews are selected by creation
     * time and review ID, independent of input order. Never use as the PP full-statistics reply
     * without a reviewed contract change.
     */
    public Averages calculateRecentAverages(String providerId, Iterable<Review> activeReviews, int maxReviews) {
        requireProvider(providerId);
        Objects.requireNonNull(activeReviews, "activeReviews");
        if (maxReviews < 1 || maxReviews > MAX_AVERAGE_SAMPLE) {
            throw new IllegalArgumentException("Average sample must be between 1 and 100");
        }
        var recent = new PriorityQueue<Review>(maxReviews, BY_CREATION);
        for (Review review : activeReviews) {
            requireScope(providerId, review);
            if (recent.size() < maxReviews) {
                recent.add(review);
            } else if (BY_CREATION.compare(review, recent.element()) > 0) {
                recent.remove();
                recent.add(review);
            }
        }
        var totals = new Totals();
        recent.forEach(totals::add);
        var scores = new EnumMap<RatingCategory, Score>(RatingCategory.class);
        for (RatingCategory category : CATEGORIES) {
            scores.put(category, totals.categoryScore(category));
        }
        return new Averages(totals.overallScore(), scores);
    }

    private static void requireProvider(String providerId) {
        if (providerId == null || providerId.isBlank()) {
            throw new IllegalArgumentException("Provider ID is required");
        }
    }

    private static void requireScope(String providerId, Review review) {
        Objects.requireNonNull(review, "review");
        if (!providerId.equals(review.providerId())) {
            throw new IllegalArgumentException("Review belongs to another provider");
        }
    }

    private static Score score(long sum, long count) {
        return new Score(count, count == 0 ? null : BigDecimal.valueOf(sum)
                .divide(BigDecimal.valueOf(count), 1, RoundingMode.HALF_UP));
    }

    private static final class Totals {
        private long overallCount;
        private long overallSum;
        private final long[] counts = new long[CATEGORIES.length];
        private final long[] sums = new long[CATEGORIES.length];

        private void add(Review review) {
            overallCount++;
            overallSum += review.scores().overall();
            for (RatingCategory category : CATEGORIES) {
                Integer value = review.scores().score(category);
                if (value != null) {
                    counts[category.ordinal()]++;
                    sums[category.ordinal()] += value;
                }
            }
        }

        private Score overallScore() {
            return score(overallSum, overallCount);
        }

        private Score categoryScore(RatingCategory category) {
            return score(sums[category.ordinal()], counts[category.ordinal()]);
        }
    }
}
