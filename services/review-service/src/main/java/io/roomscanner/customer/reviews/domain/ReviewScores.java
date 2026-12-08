package io.roomscanner.customer.reviews.domain;

import java.util.Objects;

/** Overall is independent; absent subcategory scores are not zero. */
public record ReviewScores(int overall, Integer service, Integer friendliness, Integer room) {

    public ReviewScores {
        StarBand.fromScore(overall);
        validateOptional(service);
        validateOptional(friendliness);
        validateOptional(room);
    }

    private static void validateOptional(Integer score) {
        if (score != null) {
            StarBand.fromScore(score);
        }
    }

    public Integer score(RatingCategory category) {
        return switch (Objects.requireNonNull(category)) {
            case SERVICE -> service;
            case FRIENDLINESS -> friendliness;
            case ROOM -> room;
        };
    }
}
