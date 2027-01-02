package io.roomscanner.customer.reviews.application;

import io.roomscanner.customer.reviews.application.HotelReviewPages.Item;
import io.roomscanner.customer.reviews.application.HotelReviewPages.Source;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import tools.jackson.databind.json.JsonMapper;

/** Preflight for the proposed public response, without enabling a browser route. */
final class HotelReviewPageBudget {
  static final int MAX_BYTES = 1024 * 1024;
  private static final UUID CURSOR_PLACEHOLDER = new UUID(0, 0);
  private static final JsonMapper JSON = JsonMapper.builder().build();

  private HotelReviewPageBudget() {}

  private record Envelope(
      UUID providerId, String cityCode, String source, List<Item> items, UUID nextCursor) {}

  static int size(UUID providerId, String cityCode, Source source, List<Item> items, boolean more) {
    // Browser cursors are fixed-length UUID strings. Measuring a placeholder before allocating
    // the actual handle prevents retaining continuation state for an oversized response.
    return JSON.writeValueAsBytes(
            new Envelope(
                providerId,
                cityCode,
                source.name().toLowerCase(Locale.ROOT),
                items,
                more ? CURSOR_PLACEHOLDER : null))
        .length;
  }

  static int checkedLimit(int maxBytes) {
    if (maxBytes < 1 || maxBytes > MAX_BYTES)
      throw new IllegalArgumentException("Invalid proposed review response budget");
    return maxBytes;
  }
}
