package io.roomscanner.customer.discovery.adapters.in.web;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.roomscanner.customer.discovery.application.ProviderRating;
import java.math.BigDecimal;
import java.util.List;

/** Proposed CP-only projection; null members are deliberate when both sources are missing. */
@JsonInclude(JsonInclude.Include.ALWAYS)
record ProviderRatingView(
    BigDecimal overallAverage, Long reviewCount, String asOf, List<String> missingSources) {
  static ProviderRatingView from(ProviderRating rating) {
    return rating == null
        ? null
        : new ProviderRatingView(
            rating.overallAverage(), rating.reviewCount(), rating.asOf(), rating.missingSources());
  }
}
