package io.roomscanner.customer.reviews.adapters.in.kafka;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.stereotype.Component;

@Component("publicReviewFeedKafka")
public final class PublicReviewFeedKafkaHealthIndicator implements HealthIndicator {
  private final boolean enabled;
  private final ObjectProvider<KafkaListenerEndpointRegistry> registries;

  public PublicReviewFeedKafkaHealthIndicator(
      @Value("${reviews.public-feed.kafka.enabled:false}") boolean enabled,
      ObjectProvider<KafkaListenerEndpointRegistry> registries) {
    this.enabled = enabled;
    this.registries = registries;
  }

  @Override
  public Health health() {
    return RatingKafkaHealthIndicator.listenerHealth(
        enabled, registries, PublicReviewFeedKafkaListener.LISTENER_ID);
  }
}
