package io.roomscanner.customer.reviews.adapters.out.persistence;

import io.roomscanner.customer.reviews.application.PublicReviewFeed;
import io.roomscanner.customer.reviews.application.port.ReviewShardRepository.Cursor;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.redis.core.StringRedisTemplate;

/** Shared, expiring cursor storage. Tokens contain no provider, review or customer identifiers. */
public final class RedisPublicReviewCursors implements PublicReviewFeed.Cursors {
  private final StringRedisTemplate redis;
  private final Duration retention;

  public RedisPublicReviewCursors(StringRedisTemplate redis, Duration retention) {
    this.redis = Objects.requireNonNull(redis);
    this.retention = Objects.requireNonNull(retention);
    if (retention.isZero() || retention.isNegative()) {
      throw new IllegalArgumentException("Public cursor retention must be positive");
    }
  }

  @Override
  public Optional<Cursor> resolve(UUID provider, String token) {
    if (!token.matches("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")) return Optional.empty();
    String value = redis.opsForValue().get(key(provider, token));
    if (value == null) return Optional.empty();
    String[] parts = value.split("/", -1);
    if (parts.length != 2) throw new IllegalStateException("Unreadable public cursor");
    return Optional.of(new Cursor(Instant.parse(parts[0]), UUID.fromString(parts[1])));
  }

  @Override
  public String issue(UUID provider, Cursor position) {
    String token = UUID.randomUUID().toString();
    String value = position.createdAt() + "/" + position.reviewId();
    if (!Boolean.TRUE.equals(
        redis.opsForValue().setIfAbsent(key(provider, token), value, retention))) {
      throw new IllegalStateException("Could not store public cursor");
    }
    return token;
  }

  private static String key(UUID provider, String token) {
    return "reviews:local-public:v1:" + provider + ":" + token;
  }
}
