package io.roomscanner.customer.reviews.application;

import io.roomscanner.customer.reviews.domain.FeedbackOption;
import io.roomscanner.customer.reviews.domain.RatingCategory;
import io.roomscanner.customer.reviews.domain.ReviewScores;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.UnaryOperator;

/** Immutable edit command matching the pinned ReviewPatch object; apply to locked content. */
public final class ReviewEditPatch implements UnaryOperator<ReviewContent> {
  private static final Set<String> FIELDS = Set.of("overall", "subratings", "feedback", "comment");

  /** Structural error for the future HTTP adapter to map to 400. */
  public static final class Malformed extends IllegalArgumentException {
    private Malformed() {
      super("Invalid review patch");
    }
  }

  private final Integer overall;
  private final Map<RatingCategory, Integer> scores;
  private final Map<RatingCategory, List<FeedbackOption>> feedback;
  private final boolean commentPresent;
  private final String comment;

  private ReviewEditPatch(
      Integer overall,
      Map<RatingCategory, Integer> scores,
      Map<RatingCategory, List<FeedbackOption>> feedback,
      boolean commentPresent,
      String comment) {
    this.overall = overall;
    this.scores = Map.copyOf(scores);
    this.feedback = Map.copyOf(feedback);
    this.commentPresent = commentPresent;
    this.comment = comment;
  }

  /**
   * Accept an already parsed JSON object. The HTTP adapter must reject duplicate JSON keys and
   * enforce a bounded request size before calling this method.
   */
  public static ReviewEditPatch from(Map<?, ?> fields) {
    if (fields == null
        || fields.isEmpty()
        || fields.keySet().stream()
            .anyMatch(key -> !(key instanceof String name) || !FIELDS.contains(name))) {
      throw new Malformed();
    }
    Integer overall = fields.containsKey("overall") ? score(fields.get("overall")) : null;
    var scores = new EnumMap<RatingCategory, Integer>(RatingCategory.class);
    if (fields.containsKey("subratings")) {
      object(fields.get("subratings"))
          .forEach((key, value) -> scores.put(category(key), score(value)));
    }
    var feedback = new EnumMap<RatingCategory, List<FeedbackOption>>(RatingCategory.class);
    if (fields.containsKey("feedback")) {
      object(fields.get("feedback"))
          .forEach(
              (key, value) -> {
                var category = category(key);
                feedback.put(category, options(category, value));
              });
    }
    Object comment = fields.get("comment");
    if (comment != null && !(comment instanceof String)) {
      throw new Malformed();
    }
    return new ReviewEditPatch(
        overall, scores, feedback, fields.containsKey("comment"), (String) comment);
  }

  private static Map<?, ?> object(Object value) {
    if (!(value instanceof Map<?, ?> map)) {
      throw new Malformed();
    }
    return map;
  }

  private static RatingCategory category(Object key) {
    if (!(key instanceof String name)) {
      throw new Malformed();
    }
    return switch (name) {
      case "service" -> RatingCategory.SERVICE;
      case "friendliness" -> RatingCategory.FRIENDLINESS;
      case "room" -> RatingCategory.ROOM;
      default -> throw new Malformed();
    };
  }

  private static int score(Object value) {
    // JSON Schema integers include 1.0 and integral exponent notation. Preserve
    // exact numeric values across parser settings; never coerce text or round.
    if (!(value instanceof Number number)) {
      throw new Malformed();
    }
    final int result;
    try {
      result = new BigDecimal(number.toString()).intValueExact();
    } catch (NumberFormatException | ArithmeticException invalid) {
      throw new Malformed();
    }
    if (result < 1 || result > 5) {
      throw new IllegalArgumentException("Rating must be between 1 and 5");
    }
    return result;
  }

  private static List<FeedbackOption> options(RatingCategory category, Object value) {
    if (!(value instanceof List<?> list) || list.size() > 2) {
      throw new Malformed();
    }
    List<FeedbackOption> result = new ArrayList<>();
    for (Object item : list) {
      if (!(item instanceof String code)) {
        throw new Malformed();
      }
      FeedbackOption option;
      try {
        option = FeedbackOption.valueOf(code);
      } catch (IllegalArgumentException failure) {
        throw new IllegalArgumentException("Unknown feedback option");
      }
      if (option.category() != category || result.contains(option)) {
        throw new IllegalArgumentException("Invalid feedback selection");
      }
      result.add(option);
    }
    return List.copyOf(result);
  }

  @Override
  public ReviewContent apply(ReviewContent current) {
    var old = current.scores();
    var next =
        new ReviewScores(
            overall == null ? old.overall() : overall,
            scores.getOrDefault(RatingCategory.SERVICE, old.service()),
            scores.getOrDefault(RatingCategory.FRIENDLINESS, old.friendliness()),
            scores.getOrDefault(RatingCategory.ROOM, old.room()));
    List<FeedbackOption> selected = new ArrayList<>();
    for (var category : RatingCategory.values()) {
      if (feedback.containsKey(category)) {
        selected.addAll(feedback.get(category));
      } else {
        current.feedback().stream()
            .filter(option -> option.category() == category)
            .forEach(selected::add);
      }
    }
    // Validate the merged content. A score-band change requires compatible feedback or [].
    return new ReviewContent(next, selected, commentPresent ? comment : current.comment());
  }
}
