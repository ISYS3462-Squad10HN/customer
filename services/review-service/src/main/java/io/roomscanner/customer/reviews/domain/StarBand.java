package io.roomscanner.customer.reviews.domain;

public enum StarBand {
    LOW("1_2_STARS"), MEDIUM("3_STARS"), HIGH("4_5_STARS");

    private final String code;

    StarBand(String code) {
        this.code = code;
    }

    public String code() {
        return code;
    }

    public static StarBand fromScore(int score) {
        if (score < 1 || score > 5) {
            throw new IllegalArgumentException("Score must be between 1 and 5");
        }
        return score <= 2 ? LOW : score == 3 ? MEDIUM : HIGH;
    }
}
