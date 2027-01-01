package io.roomscanner.customer.discovery.application;

import java.math.BigDecimal;
import java.util.List;

/** An already-combined PMS rating; CP never adds its local reviews to it. */
public record ProviderRating(
    BigDecimal overallAverage, Long reviewCount, String asOf, List<String> missingSources) {
  public ProviderRating {
    missingSources = List.copyOf(missingSources);
  }
}
