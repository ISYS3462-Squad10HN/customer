package io.roomscanner.customer.identity.adapters.out.redis;

import io.roomscanner.customer.identity.application.SignInPorts.LoginAttempts;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;

/**
 * Account-level sliding window of failed sign-ins (CP-LOGIN-M02). Keys use the customer ID only, so
 * email and phone attempts count together and no identifier is stored. One Lua script prunes the
 * window, records the failure and sets the lock atomically, so concurrent failures on several
 * instances cannot all slip under the limit. A second script confirms a right password: it checks
 * the lock and resets the window in one step.
 */
public final class RedisLoginAttempts implements LoginAttempts {
  // KEYS: failures (sorted set of attempt times), lock. ARGV: now ms, window ms, limit, lock ms,
  // unique member. Returns the new lock in ms, or 0.
  private static final RedisScript<Long> RECORD_FAILURE =
      RedisScript.of(
          """
          local lock = redis.call('PTTL', KEYS[2])
          if lock > 0 then return lock end
          local now = tonumber(ARGV[1])
          local window = tonumber(ARGV[2])
          redis.call('ZREMRANGEBYSCORE', KEYS[1], '-inf', now - window)
          redis.call('ZADD', KEYS[1], now, ARGV[5])
          redis.call('PEXPIRE', KEYS[1], window)
          if redis.call('ZCARD', KEYS[1]) >= tonumber(ARGV[3]) then
            redis.call('SET', KEYS[2], '1', 'PX', ARGV[4])
            redis.call('DEL', KEYS[1])
            return tonumber(ARGV[4])
          end
          return 0
          """,
          Long.class);

  // KEYS: failures, lock. Returns the active lock in ms, or 0 after resetting the failures.
  private static final RedisScript<Long> CONFIRM_SUCCESS =
      RedisScript.of(
          """
          local lock = redis.call('PTTL', KEYS[2])
          if lock > 0 then return lock end
          redis.call('DEL', KEYS[1])
          return 0
          """,
          Long.class);

  private final StringRedisTemplate redis;
  private final Settings settings;

  /** Defaults follow the contract: five failures within 60 seconds lock for 15 minutes. */
  public record Settings(int limit, Duration window, Duration lock) {
    public static final Settings CONTRACT =
        new Settings(5, Duration.ofSeconds(60), Duration.ofMinutes(15));

    public Settings {
      if (limit < 1 || !window.isPositive() || !lock.isPositive()) {
        throw new IllegalArgumentException("Lockout settings must be positive");
      }
    }
  }

  public RedisLoginAttempts(StringRedisTemplate redis, Settings settings) {
    this.redis = redis;
    this.settings = settings;
  }

  @Override
  public Optional<Duration> lockedFor(UUID customerId, Instant now) {
    Long remaining = redis.getExpire(lockKey(customerId), TimeUnit.MILLISECONDS);
    return remaining != null && remaining > 0
        ? Optional.of(Duration.ofMillis(remaining))
        : Optional.empty();
  }

  @Override
  public Optional<Duration> recordFailure(UUID customerId, Instant now) {
    Long lock =
        redis.execute(
            RECORD_FAILURE,
            List.of(failuresKey(customerId), lockKey(customerId)),
            Long.toString(now.toEpochMilli()),
            Long.toString(settings.window().toMillis()),
            Integer.toString(settings.limit()),
            Long.toString(settings.lock().toMillis()),
            UUID.randomUUID().toString());
    return result(lock);
  }

  @Override
  public Optional<Duration> confirmSuccess(UUID customerId, Instant now) {
    return result(
        redis.execute(CONFIRM_SUCCESS, List.of(failuresKey(customerId), lockKey(customerId))));
  }

  @Override
  public void clear(UUID customerId) {
    redis.delete(List.of(failuresKey(customerId), lockKey(customerId)));
  }

  private static Optional<Duration> result(Long lock) {
    if (lock == null) {
      throw new IllegalStateException("Redis returned no lockout result");
    }
    return lock > 0 ? Optional.of(Duration.ofMillis(lock)) : Optional.empty();
  }

  static String failuresKey(UUID customerId) {
    return "identity:login:failures:{" + customerId + "}";
  }

  static String lockKey(UUID customerId) {
    return "identity:login:lock:{" + customerId + "}";
  }
}
