package io.roomscanner.customer.reviews.adapters.in.kafka;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.stereotype.Component;

/** Local consumer readiness only; no broker RPC, shard read or diagnostic details in a probe. */
@Component("ratingKafka")
public final class RatingKafkaHealthIndicator implements HealthIndicator {
  private final boolean enabled;
  private final ObjectProvider<KafkaListenerEndpointRegistry> registries;

  public RatingKafkaHealthIndicator(
      @Value("${reviews.ratings.kafka.enabled:false}") boolean enabled,
      ObjectProvider<KafkaListenerEndpointRegistry> registries) {
    this.enabled = enabled;
    this.registries = registries;
  }

  @Override
  public Health health() {
    return listenerHealth(enabled, registries, RatingKafkaListener.LISTENER_ID);
  }

  static Health listenerHealth(
      boolean enabled,
      ObjectProvider<KafkaListenerEndpointRegistry> registries,
      String listenerId) {
    if (!enabled) return Health.up().build();
    try {
      var registry = registries.getIfAvailable();
      var container = registry == null ? null : registry.getListenerContainer(listenerId);
      if (container == null
          || !container.isRunning()
          || !container.isInExpectedState()
          || container.isPauseRequested()
          || container.isContainerPaused()) return Health.down().build();
      // A healthy group member may be idle when there are fewer partitions than instances.
      return Health.up().build();
    } catch (RuntimeException unavailable) {
      return Health.down().build();
    }
  }
}
