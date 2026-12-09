package io.roomscanner.customer.reviews.application;

import static io.roomscanner.customer.reviews.application.RatingCachePolicy.RefreshMode.*;
import static io.roomscanner.customer.reviews.application.RatingCachePolicy.WritePolicy.*;
import static org.junit.jupiter.api.Assertions.*;

import java.time.Duration;
import org.junit.jupiter.api.Test;

// FOUNDATION TEST: configuration values only; no live Redis or scheduled execution.
class RatingCachePolicyFoundationTest {
  @Test
  void acceptsExplicitFourOrFiveHourPolicies() {
    var scheduled = new RatingCachePolicy(100, Duration.ofHours(4), SCHEDULED, INVALIDATE_ON_WRITE);
    assertEquals(100, scheduled.maxReviews());
    assertEquals(Duration.ofHours(4), scheduled.refreshInterval());
    assertEquals(SCHEDULED, scheduled.refreshMode());
    assertEquals(INVALIDATE_ON_WRITE, scheduled.writePolicy());
    assertDoesNotThrow(
        () -> new RatingCachePolicy(50, Duration.ofHours(5), ON_DEMAND, REFRESH_INTERVAL_ONLY));
    assertThrows(
        IllegalArgumentException.class,
        () -> new RatingCachePolicy(101, Duration.ofHours(4), SCHEDULED, INVALIDATE_ON_WRITE));
    assertThrows(
        IllegalArgumentException.class,
        () -> new RatingCachePolicy(0, Duration.ofHours(4), SCHEDULED, INVALIDATE_ON_WRITE));
    assertThrows(
        IllegalArgumentException.class,
        () -> new RatingCachePolicy(100, Duration.ZERO, SCHEDULED, INVALIDATE_ON_WRITE));
    assertThrows(
        IllegalArgumentException.class,
        () -> new RatingCachePolicy(100, Duration.ofSeconds(-1), SCHEDULED, INVALIDATE_ON_WRITE));
  }
}
