package io.roomscanner.customer.identity.adapters.out.redis;

import io.roomscanner.customer.identity.application.SsoPorts.UsedAttempts;
import java.time.Duration;
import org.springframework.data.redis.core.StringRedisTemplate;

/**
 * Used SSO attempts in the Identity session Redis (#20). One {@code SET NX} decides which of
 * several callbacks may redeem its code, on any instance. The instance uses {@code noeviction}, so
 * a claim is never dropped early.
 */
public final class RedisUsedAttempts implements UsedAttempts {
  private final StringRedisTemplate redis;

  public RedisUsedAttempts(StringRedisTemplate redis) {
    this.redis = redis;
  }

  @Override
  public boolean claim(String state, Duration lifetime) {
    Boolean first = redis.opsForValue().setIfAbsent(key(state), "1", lifetime);
    if (first == null) {
      throw new IllegalStateException("Redis returned no claim result");
    }
    return first;
  }

  static String key(String state) {
    return "identity:sso:used:" + state;
  }
}
