package io.roomscanner.customer.reviews.adapters.in.http;

import io.roomscanner.customer.reviews.application.CustomerReviewService;
import io.roomscanner.customer.reviews.application.port.ReviewEligibilityAvailability;
import io.roomscanner.customer.reviews.application.port.ReviewShardRepository;
import java.time.Clock;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "reviews.private-http.enabled", havingValue = "true")
class PrivateReviewsConfiguration {
  @Bean
  CustomerReviewService customerReviewService(
      ReviewShardRepository primary, ObjectProvider<ReviewEligibilityAvailability> eligibility) {
    Clock clock = Clock.systemUTC();
    return new CustomerReviewService(
        primary,
        clock,
        () -> newReviewId(clock),
        () -> eligibility.getIfAvailable(() -> () -> false).available());
  }

  static UUID newReviewId(Clock clock) {
    // Same RFC UUIDv7 layout as Commerce Ids, preserving the random UUID's variant bits.
    UUID random = UUID.randomUUID();
    return new UUID(
        (clock.millis() << 16) | 0x7000L | (random.getMostSignificantBits() & 0xfffL),
        random.getLeastSignificantBits());
  }
}
