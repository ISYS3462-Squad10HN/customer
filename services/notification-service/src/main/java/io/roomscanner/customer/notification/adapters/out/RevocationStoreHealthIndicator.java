package io.roomscanner.customer.notification.adapters.out;

import java.time.Duration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.stereotype.Component;

/** Checks the same restricted Redis operation used to verify customer sessions. */
@Component("revocationStore")
@ConditionalOnProperty(name = "notification.revocation-health.enabled", havingValue = "true")
final class RevocationStoreHealthIndicator implements HealthIndicator {
  private static final String KEY = "identity:revoked:00000000-0000-0000-0000-000000000000";
  private static final Duration TIMEOUT = Duration.ofSeconds(2);
  private final ReactiveStringRedisTemplate redis;

  RevocationStoreHealthIndicator(ReactiveStringRedisTemplate redis) {
    this.redis = redis;
  }

  @Override
  public Health health() {
    try {
      return redis.hasKey(KEY).block(TIMEOUT) == null ? Health.down().build() : Health.up().build();
    } catch (RuntimeException unavailable) {
      return Health.down().build();
    }
  }
}
