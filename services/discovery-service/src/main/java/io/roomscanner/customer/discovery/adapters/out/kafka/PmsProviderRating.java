package io.roomscanner.customer.discovery.adapters.out.kafka;

import io.roomscanner.customer.discovery.application.ProviderRating;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import tools.jackson.databind.JsonNode;

/** Optional Part 1/5 enrichment. An invalid rating must not make valid inventory unavailable. */
final class PmsProviderRating {
  private static final Set<String> SOURCES = Set.of("SQUAD-9", "SQUAD-10");
  private static final long MAX_SAFE_BROWSER_COUNT = 9_007_199_254_740_991L;
  private static final BigDecimal MAX_AVERAGE = BigDecimal.valueOf(5);

  private PmsProviderRating() {}

  static ProviderRating read(JsonNode node) {
    if (!node.isObject()
        || !node.has("overallAverage")
        || !node.has("reviewCount")
        || !node.has("asOf")) return null;
    var missing = node.path("missingSources");
    if (!missing.isArray() || missing.size() > SOURCES.size()) return null;
    List<String> codes = new ArrayList<>();
    for (var source : missing) {
      if (!source.isString()) return null;
      String code = source.asString();
      if (!SOURCES.contains(code) || codes.contains(code)) return null;
      codes.add(code);
    }
    var average = node.get("overallAverage");
    var count = node.get("reviewCount");
    var asOf = node.get("asOf");
    if (codes.size() == SOURCES.size()) {
      return average.isNull() && count.isNull() && asOf.isNull()
          ? new ProviderRating(null, null, null, codes)
          : null;
    }
    if (!count.isIntegralNumber() || !count.canConvertToLong() || !asOf.isString()) return null;
    long total = count.asLong();
    if (total < 0 || total > MAX_SAFE_BROWSER_COUNT) return null;
    String timestamp = asOf.asString();
    try {
      Instant.parse(timestamp);
    } catch (DateTimeParseException invalid) {
      return null;
    }
    if (total == 0)
      return average.isNull() ? new ProviderRating(null, total, timestamp, codes) : null;
    if (!average.isNumber()) return null;
    var value = average.decimalValue();
    if (value.compareTo(BigDecimal.ONE) < 0
        || value.compareTo(MAX_AVERAGE) > 0
        || value.stripTrailingZeros().scale() > 1) return null;
    return new ProviderRating(value, total, timestamp, codes);
  }
}
