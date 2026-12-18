package io.roomscanner.customer.reviews.application;

import static org.junit.jupiter.api.Assertions.*;

import io.roomscanner.customer.reviews.domain.ReviewScores;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

class ReviewEditPatchNumericTest {
  private static final ReviewContent ORIGINAL =
      new ReviewContent(new ReviewScores(5, null, null, null), List.of(), null);

  static Stream<Number> integralValues() {
    return Stream.of(
        1, 1L, 1.0, 1.0f, BigInteger.ONE, new BigDecimal("1.000"), new BigDecimal("1e0"));
  }

  @ParameterizedTest
  @MethodSource("integralValues")
  void preservesSchemaIntegerSemanticsAcrossJsonParserRepresentations(Number value) {
    var patch =
        ReviewEditPatch.from(Map.of("overall", value, "subratings", Map.of("service", value)));
    var result = patch.apply(ORIGINAL);
    assertEquals(1, result.scores().overall());
    assertEquals(1, result.scores().service());
  }

  static Stream<Object> invalidValues() {
    return Stream.of(
        null,
        "1",
        true,
        1.5,
        new BigDecimal("1.00000000000000000001"),
        Double.NaN,
        Double.POSITIVE_INFINITY,
        BigInteger.ONE.shiftLeft(100),
        0,
        6);
  }

  @ParameterizedTest
  @MethodSource("invalidValues")
  void rejectsTextFractionsNonfiniteValuesAndOverflowWithoutRounding(Object value) {
    assertThrows(
        IllegalArgumentException.class,
        () -> ReviewEditPatch.from(Collections.singletonMap("overall", value)));
  }
}
