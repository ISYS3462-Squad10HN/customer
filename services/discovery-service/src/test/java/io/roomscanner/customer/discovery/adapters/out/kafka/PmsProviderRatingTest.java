package io.roomscanner.customer.discovery.adapters.out.kafka;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class PmsProviderRatingTest {
  private static final String KNOWN =
      "{\"overallAverage\":4.5,\"reviewCount\":40,\"asOf\":\"2027-01-01T01:30:00Z\",\"missingSources\":[]}";

  @Test
  void readsVerifiedValuesWithoutReroundingOrReplacingSourceTimestamp() {
    var rating = PmsProviderRating.read(PmsGateway.REPLY_JSON.readTree(KNOWN));
    assertThat(rating.overallAverage()).isEqualTo(new BigDecimal("4.5"));
    assertThat(rating.reviewCount()).isEqualTo(40);
    assertThat(rating.asOf()).isEqualTo("2027-01-01T01:30:00Z");
    assertThat(rating.missingSources()).isEmpty();
  }

  @ParameterizedTest
  @ValueSource(strings = {"[]", "[\"SQUAD-10\"]"})
  void zeroNeverBecomesAnAverage(String missing) {
    var rating =
        PmsProviderRating.read(
            PmsGateway.REPLY_JSON.readTree(
                KNOWN.replace("4.5", "null").replace("40", "0").replace("[]", missing)));
    assertThat(rating.overallAverage()).isNull();
    assertThat(rating.reviewCount()).isZero();
    assertThat(rating.asOf()).isEqualTo("2027-01-01T01:30:00Z");
    assertThat(rating.missingSources()).hasSize(missing.equals("[]") ? 0 : 1);
  }

  @Test
  void bothMissingRequiresNullRatingCountAndTimestamp() {
    var raw =
        "{\"overallAverage\":null,\"reviewCount\":null,\"asOf\":null,"
            + "\"missingSources\":[\"SQUAD-9\",\"SQUAD-10\"]}";
    var rating = PmsProviderRating.read(PmsGateway.REPLY_JSON.readTree(raw));
    assertThat(rating.overallAverage()).isNull();
    assertThat(rating.reviewCount()).isNull();
    assertThat(rating.asOf()).isNull();
    assertThat(rating.missingSources()).containsExactly("SQUAD-9", "SQUAD-10");
    assertThat(
            PmsProviderRating.read(
                PmsGateway.REPLY_JSON.readTree(
                    raw.replace("\"reviewCount\":null", "\"reviewCount\":0"))))
        .isNull();
    assertThat(
            PmsProviderRating.read(
                PmsGateway.REPLY_JSON.readTree(
                    raw.replace("\"asOf\":null", "\"asOf\":\"2027-01-01T01:30:00Z\""))))
        .isNull();
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "null",
        "{}",
        "{\"overallAverage\":4.5}",
        "{\"overallAverage\":4.5,\"reviewCount\":40}",
        "{\"overallAverage\":4.5,\"reviewCount\":40,\"asOf\":\"2027-01-01T01:30:00Z\"}",
        "{\"overallAverage\":4.5,\"reviewCount\":40,\"asOf\":\"2027-01-01T01:30:00Z\",\"missingSources\":[\"SQUAD-9\",\"SQUAD-10\"]}",
        "{\"overallAverage\":null,\"reviewCount\":40,\"asOf\":null,\"missingSources\":[]}",
      })
  void omitsLegacyAndInconsistentObjects(String input) {
    assertThat(PmsProviderRating.read(PmsGateway.REPLY_JSON.readTree(input))).isNull();
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "[true]",
        "[\"SQUAD-4\"]",
        "[\"SQUAD-9\",\"SQUAD-9\"]",
        "[\"SQUAD-9\",\"SQUAD-10\",\"SQUAD-4\"]",
        "null",
      })
  void rejectsUnexpectedOrDuplicateSources(String sources) {
    assertThat(PmsProviderRating.read(PmsGateway.REPLY_JSON.readTree(KNOWN.replace("[]", sources))))
        .isNull();
  }

  @ParameterizedTest
  @ValueSource(
      strings = {"null", "\"40\"", "1.0", "0", "-1", "9007199254740992", "9223372036854775808"})
  void rejectsFalseZeroAndInvalidNumericReviewCount(String count) {
    assertThat(PmsProviderRating.read(PmsGateway.REPLY_JSON.readTree(KNOWN.replace("40", count))))
        .isNull();
  }

  @ParameterizedTest
  @ValueSource(strings = {"null", "\"4.5\"", "0.9", "5.1", "4.45", "4.5000000000000001", "1e309"})
  void rejectsInvalidPositiveCountAverage(String average) {
    assertThat(
            PmsProviderRating.read(PmsGateway.REPLY_JSON.readTree(KNOWN.replace("4.5", average))))
        .isNull();
  }

  @Test
  void rejectsMissingOrInvalidSourceTimestamp() {
    assertThat(
            PmsProviderRating.read(
                PmsGateway.REPLY_JSON.readTree(
                    KNOWN.replace("2027-01-01T01:30:00Z", "not-a-date"))))
        .isNull();
  }
}
