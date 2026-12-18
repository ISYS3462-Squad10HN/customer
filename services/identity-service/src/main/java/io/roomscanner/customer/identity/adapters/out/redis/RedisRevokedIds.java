package io.roomscanner.customer.identity.adapters.out.redis;

import io.roomscanner.customer.identity.application.SessionPorts.RevokedIds;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.springframework.data.redis.core.StringRedisTemplate;

/**
 * Revoked access-token IDs ({@code jti}) and session IDs ({@code sid}) in the Identity session
 * Redis (CP-LOGIN-M04). The gateway must refuse an access token when either key exists. Keys expire
 * once no token they cover can still be valid. The instance uses {@code noeviction}, so a
 * revocation is never dropped early.
 */
public final class RedisRevokedIds implements RevokedIds {
  private final StringRedisTemplate redis;

  public RedisRevokedIds(StringRedisTemplate redis) {
    this.redis = redis;
  }

  @Override
  public boolean anyRevoked(List<UUID> ids) {
    Long found = redis.countExistingKeys(ids.stream().map(RedisRevokedIds::key).toList());
    if (found == null) {
      throw new IllegalStateException("Redis returned no revocation result");
    }
    return found > 0;
  }

  @Override
  public void revoke(List<UUID> ids, Duration lifetime) {
    for (UUID id : ids) {
      redis.opsForValue().set(key(id), "1", lifetime);
    }
  }

  static String key(UUID id) {
    return "identity:revoked:" + id;
  }
}
