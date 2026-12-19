package io.roomscanner.customer.identity.adapters.out.redis;

import io.roomscanner.customer.identity.application.RegistrationPorts.Identifier;
import io.roomscanner.customer.identity.application.SignInPorts.Route;
import io.roomscanner.customer.identity.application.SignInPorts.RouteCache;
import io.roomscanner.customer.identity.domain.ShardId;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.redis.core.StringRedisTemplate;

/**
 * Identifier-to-shard map in the Identity Redis (CP-LOGIN-U04). Keys hold a SHA-256 of the
 * normalised identifier, so the cache stores no email address or phone number; values hold the
 * shard and customer ID. Entries expire, and the directory stays authoritative.
 */
public final class RedisRouteCache implements RouteCache {
  private final StringRedisTemplate redis;
  private final Duration ttl;

  public RedisRouteCache(StringRedisTemplate redis, Duration ttl) {
    this.redis = redis;
    this.ttl = ttl;
  }

  @Override
  public Optional<Route> find(Identifier type, String key) {
    String value = redis.opsForValue().get(redisKey(type, key));
    if (value == null) {
      return Optional.empty();
    }
    int split = value.indexOf(':');
    try {
      return Optional.of(
          new Route(
              UUID.fromString(value.substring(split + 1)),
              ShardId.valueOf(value.substring(0, split))));
    } catch (IllegalArgumentException | StringIndexOutOfBoundsException malformed) {
      return Optional.empty();
    }
  }

  @Override
  public void remember(Identifier type, String key, Route route) {
    redis
        .opsForValue()
        .set(redisKey(type, key), route.shard().name() + ":" + route.customerId(), ttl);
  }

  @Override
  public void forget(Identifier type, String key) {
    redis.delete(redisKey(type, key));
  }

  static String redisKey(Identifier type, String key) {
    try {
      byte[] digest =
          MessageDigest.getInstance("SHA-256").digest(key.getBytes(StandardCharsets.UTF_8));
      return "identity:route:"
          + type.name().toLowerCase(Locale.ROOT)
          + ":"
          + HexFormat.of().formatHex(digest);
    } catch (NoSuchAlgorithmException ex) {
      throw new IllegalStateException("SHA-256 is unavailable", ex);
    }
  }
}
