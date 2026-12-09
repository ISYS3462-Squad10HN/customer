package io.roomscanner.customer.reviews.domain;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

// FOUNDATION TEST: isolated domain checks; retain or replace with equivalent coverage.
class ReviewScoresFoundationTest {
    @Test
    void mapsEveryStarAndRejectsOutOfRange() {
        assertEquals(StarBand.LOW, StarBand.fromScore(1));
        assertEquals(StarBand.LOW, StarBand.fromScore(2));
        assertEquals(StarBand.MEDIUM, StarBand.fromScore(3));
        assertEquals(StarBand.HIGH, StarBand.fromScore(4));
        assertEquals(StarBand.HIGH, StarBand.fromScore(5));
        assertEquals("1_2_STARS", StarBand.LOW.code());
        assertEquals("3_STARS", StarBand.MEDIUM.code());
        assertEquals("4_5_STARS", StarBand.HIGH.code());
        assertThrows(IllegalArgumentException.class, () -> StarBand.fromScore(0));
        assertThrows(IllegalArgumentException.class, () -> StarBand.fromScore(6));
    }

    @Test
    void overallIsIndependentAndSubcategoriesAreOptional() {
        var scores = new ReviewScores(1, 5, 4, null);
        assertEquals(1, scores.overall());
        assertEquals(5, scores.score(RatingCategory.SERVICE));
        assertEquals(4, scores.score(RatingCategory.FRIENDLINESS));
        assertNull(scores.score(RatingCategory.ROOM));
        assertDoesNotThrow(() -> new ReviewScores(5, null, null, null));
        assertThrows(IllegalArgumentException.class, () -> new ReviewScores(0, null, null, null));
        assertThrows(IllegalArgumentException.class, () -> new ReviewScores(3, 6, null, null));
        assertThrows(IllegalArgumentException.class, () -> new ReviewScores(3, null, 0, null));
        assertThrows(IllegalArgumentException.class, () -> new ReviewScores(3, null, null, 6));
    }
}
