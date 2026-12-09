package io.roomscanner.customer.reviews.application;

import java.time.Duration;
import java.util.Objects;

/** Explicit configuration seam; no Redis connection or scheduler is enabled here. */
public record RatingCachePolicy(int maxReviews, Duration refreshInterval, RefreshMode refreshMode,
                                WritePolicy writePolicy) {

    public enum RefreshMode { SCHEDULED, ON_DEMAND }
    public enum WritePolicy { INVALIDATE_ON_WRITE, REFRESH_INTERVAL_ONLY }

    // SCAFFOLD [Nam / ncpz] please implement or confirm PP statistics freshness contract
    // before a consumer uses sampled averages or interval-only refresh.
    public RatingCachePolicy {
        if (maxReviews < 1 || maxReviews > RatingCalculator.MAX_AVERAGE_SAMPLE) {
            throw new IllegalArgumentException("Average sample must be between 1 and 100");
        }
        Objects.requireNonNull(refreshInterval, "refreshInterval");
        if (refreshInterval.isZero() || refreshInterval.isNegative()) {
            throw new IllegalArgumentException("Refresh interval must be positive");
        }
        Objects.requireNonNull(refreshMode, "refreshMode");
        Objects.requireNonNull(writePolicy, "writePolicy");
    }
}
