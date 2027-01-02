package io.roomscanner.customer.reviews.application.port;

/** The trusted source has caught up and can safely authorize a new review. */
@FunctionalInterface
public interface ReviewEligibilityAvailability {
  boolean available();
}
