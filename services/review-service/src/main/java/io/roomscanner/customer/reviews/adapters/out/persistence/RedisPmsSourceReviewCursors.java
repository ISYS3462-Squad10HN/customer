package io.roomscanner.customer.reviews.adapters.out.persistence;

import io.roomscanner.customer.reviews.application.PmsSourceReviewFeed;
import io.roomscanner.customer.reviews.application.port.ReviewShardRepository.Cursor;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.data.redis.core.StringRedisTemplate;

/**
 * Source-side opaque cursor positions scoped to PMS-API-18 and one provider. Not a runtime bean.
 */
public final class RedisPmsSourceReviewCursors implements PmsSourceReviewFeed.Cursors {
  private static final Pattern TOKEN = Pattern.compile("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}");
  private final StringRedisTemplate redis;
  private final Duration retention;

  public RedisPmsSourceReviewCursors(StringRedisTemplate redis, Duration retention) {
    this.redis = Objects.requireNonNull(redis);
    this.retention = Objects.requireNonNull(retention);
    if (retention.isZero() || retention.isNegative()) {
      throw new IllegalArgumentException("PMS source cursor retention must be positive");
    }
  }

  @Override
  public Optional<Cursor> resolve(UUID provider, String token) {
    if (!TOKEN.matcher(token).matches()) return Optional.empty();
    String value = redis.opsForValue().get(key(provider, token));
    if (value == null) return Optional.empty();
    String[] parts = value.split("/", -1);
    if (parts.length != 2 || !TOKEN.matcher(parts[1]).matches()) {
      throw new IllegalStateException("Unreadable PMS source cursor");
    }
    return Optional.of(new Cursor(Instant.parse(parts[0]), UUID.fromString(parts[1])));
  }

  @Override
  public UUID issue(UUID provider, Cursor position) {
    UUID token = UUID.randomUUID();
    String value = position.createdAt() + "/" + position.reviewId();
    if (!Boolean.TRUE.equals(
        redis.opsForValue().setIfAbsent(key(provider, token.toString()), value, retention))) {
      throw new IllegalStateException("Could not store PMS source cursor");
    }
    return token;
  }

  private static String key(UUID provider, String token) {
    return "reviews:pms-source:v1:" + provider + ":" + token;
  }
}
