package io.roomscanner.customer.commerce.adapters.out;

import io.roomscanner.customer.commerce.application.ReplyCache;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/** Redis-backed {@link ReplyCache}. Redis trouble is logged and treated as a miss. */
@Component
@Profile("commerce-demo")
public class ReplyCacheRedisAdapter implements ReplyCache {
  private static final Logger log = LoggerFactory.getLogger(ReplyCacheRedisAdapter.class);
  private static final String PREFIX = "commerce:reply:";
  private final StringRedisTemplate redis;

  public ReplyCacheRedisAdapter(StringRedisTemplate redis) {
    this.redis = redis;
  }

  @Override
  public void put(String correlation, String payload) {
    try {
      redis.opsForValue().set(PREFIX + correlation, payload, TTL);
    } catch (DataAccessException e) {
      log.warn(
          "Reply cache write failed for {}; Postgres outbox remains the source", correlation, e);
    }
  }

  @Override
  public Optional<String> find(String correlation) {
    try {
      return Optional.ofNullable(redis.opsForValue().get(PREFIX + correlation));
    } catch (DataAccessException e) {
      log.warn("Reply cache read failed for {}; falling back to Postgres", correlation, e);
      return Optional.empty();
    }
  }
}
