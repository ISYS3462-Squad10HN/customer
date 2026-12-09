package io.roomscanner.customer.reviews.domain;

import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;

public final class ReviewValidation {
    public static final int MAX_COMMENT_WORDS = 1_000;
    public static final int MAX_COMMENT_CHARACTERS = 10_000;
    private static final Pattern WORD = Pattern.compile("\\S+", Pattern.UNICODE_CHARACTER_CLASS);

    private ReviewValidation() {}

    /** Validate the complete resulting state after create or edit. */
    public static void validate(ReviewScores scores, List<FeedbackOption> feedback, String comment) {
        Objects.requireNonNull(scores, "scores");
        Objects.requireNonNull(feedback, "feedback");
        var seen = EnumSet.noneOf(FeedbackOption.class);
        for (FeedbackOption option : feedback) {
            Objects.requireNonNull(option, "feedback option");
            if (!seen.add(option)) {
                throw new IllegalArgumentException("Duplicate feedback: " + option.name());
            }
            Integer score = scores.score(option.category());
            if (score == null || StarBand.fromScore(score) != option.band()) {
                throw new IllegalArgumentException("Feedback does not match the category score: " + option.name());
            }
        }
        // The catalogue has exactly two unique options per category and band.
        validateComment(comment);
    }

    public static void validateComment(String comment) {
        if (comment == null) {
            return;
        }
        if (comment.codePointCount(0, comment.length()) > MAX_COMMENT_CHARACTERS) {
            throw new IllegalArgumentException("Comment exceeds 10000 characters");
        }
        var words = WORD.matcher(comment);
        int count = 0;
        while (words.find()) {
            if (++count > MAX_COMMENT_WORDS) {
                throw new IllegalArgumentException("Comment exceeds 1000 words");
            }
        }
    }
}
