package io.roomscanner.customer.identity.adapters.out.redis;

import static org.assertj.core.api.Assertions.assertThat;

import io.roomscanner.customer.identity.application.RegistrationPorts.Identifier;
import io.roomscanner.customer.identity.application.SignInPorts.Route;
import io.roomscanner.customer.identity.domain.ShardId;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;

/**
 * The route cache, lockout script, revocations and SSO claims on real Redis (#77, #82, #20). CI
 * supplies a disposable instance through IDENTITY_TEST_REDIS_HOST, _PORT and _PASSWORD; without it
 * these tests are skipped. Synthetic data.
 */
@EnabledIfEnvironmentVariable(named = "IDENTITY_TEST_REDIS_HOST", matches = ".+")
class RedisSignInStoresTest {
  static final Instant NOW = Instant.parse("2026-12-18T03:00:00Z");

  LettuceConnectionFactory connections;
  StringRedisTemplate redis;
  RedisLoginAttempts attempts;
  ExecutorService pool;

  @BeforeEach
  void setUp() {
    var config =
        new RedisStandaloneConfiguration(
            System.getenv("IDENTITY_TEST_REDIS_HOST"),
            Integer.parseInt(System.getenv("IDENTITY_TEST_REDIS_PORT")));
    String password = System.getenv("IDENTITY_TEST_REDIS_PASSWORD");
    if (password != null && !password.isEmpty()) {
      config.setPassword(password);
    }
    connections = new LettuceConnectionFactory(config);
    connections.afterPropertiesSet();
    connections.start();
    redis = new StringRedisTemplate(connections);
    attempts = new RedisLoginAttempts(redis, RedisLoginAttempts.Settings.CONTRACT);
    pool = Executors.newFixedThreadPool(10);
  }

  @AfterEach
  void tearDown() {
    pool.shutdownNow();
    connections.destroy();
  }

  @Test
  void routesRoundTripUnderAHashedKeyAndExpire() {
    var cache = new RedisRouteCache(redis, Duration.ofSeconds(30), new byte[32]);
    String email = UUID.randomUUID() + "@example.com";
    var route = new Route(UUID.randomUUID(), ShardId.B);

    assertThat(cache.find(Identifier.EMAIL, email)).isEmpty();
    cache.remember(Identifier.EMAIL, email, route);

    String key = cache.redisKey(Identifier.EMAIL, email);
    assertThat(key).doesNotContain(email).startsWith("identity:route:email:");
    assertThat(redis.getExpire(key, TimeUnit.SECONDS)).isBetween(1L, 30L);
    assertThat(cache.find(Identifier.EMAIL, email)).contains(route);
    assertThat(cache.find(Identifier.PHONE, email)).isEmpty();

    redis.opsForValue().set(key, "not-a-route");
    assertThat(cache.find(Identifier.EMAIL, email)).isEmpty();
    cache.forget(Identifier.EMAIL, email);
    assertThat(redis.hasKey(key)).isFalse();
  }

  @Test
  void aPasswordResetClearsTheLockAndTheCount() {
    UUID id = UUID.randomUUID();
    for (int i = 0; i < 5; i++) {
      attempts.recordFailure(id, NOW);
    }
    assertThat(attempts.lockedFor(id, NOW)).isPresent();

    attempts.clear(id);

    assertThat(attempts.lockedFor(id, NOW)).isEmpty();
    for (int i = 0; i < 4; i++) {
      assertThat(attempts.recordFailure(id, NOW)).isEmpty();
    }
    attempts.clear(id);
    assertThat(attempts.recordFailure(id, NOW)).isEmpty();
  }

  @Test
  void revokedIdsAreFoundUntilTheyExpire() {
    var revoked = new RedisRevokedIds(redis);
    UUID session = UUID.randomUUID();
    UUID token = UUID.randomUUID();
    UUID other = UUID.randomUUID();
    assertThat(revoked.anyRevoked(List.of(session, token))).isFalse();

    revoked.revoke(List.of(session, token), Duration.ofMinutes(16));

    assertThat(revoked.anyRevoked(List.of(session, other))).isTrue();
    assertThat(revoked.anyRevoked(List.of(other, token))).isTrue();
    assertThat(revoked.anyRevoked(List.of(other))).isFalse();
    assertThat(redis.getExpire(RedisRevokedIds.key(session), TimeUnit.SECONDS))
        .isBetween(900L, 960L);
  }

  @Test
  void onlyOneOfManyConcurrentCallbacksClaimsAnSsoAttempt() throws Exception {
    var used = new RedisUsedAttempts(redis);
    String state = UUID.randomUUID().toString();
    CountDownLatch start = new CountDownLatch(1);
    List<Future<Boolean>> results = new ArrayList<>();
    for (int i = 0; i < 10; i++) {
      Callable<Boolean> callback =
          () -> {
            start.await();
            return used.claim(state, Duration.ofMinutes(11));
          };
      results.add(pool.submit(callback));
    }
    start.countDown();
    int claimed = 0;
    for (var result : results) {
      if (result.get(30, TimeUnit.SECONDS)) {
        claimed++;
      }
    }

    assertThat(claimed).isEqualTo(1);
    assertThat(redis.getExpire(RedisUsedAttempts.key(state), TimeUnit.SECONDS))
        .isBetween(600L, 660L);
    assertThat(used.claim(UUID.randomUUID().toString(), Duration.ofMinutes(11))).isTrue();
  }

  @Test
  void theFifthFailureWithinTheWindowLocksForFifteenMinutes() {
    UUID id = UUID.randomUUID();
    for (int i = 0; i < 4; i++) {
      assertThat(attempts.recordFailure(id, NOW.plusSeconds(i * 10L))).isEmpty();
    }
    assertThat(attempts.lockedFor(id, NOW)).isEmpty();

    Optional<Duration> lock = attempts.recordFailure(id, NOW.plusSeconds(40));
    assertThat(lock).contains(Duration.ofMinutes(15));
    assertThat(attempts.lockedFor(id, NOW).orElseThrow())
        .isBetween(Duration.ofMinutes(14), Duration.ofMinutes(15));
    assertThat(redis.hasKey(RedisLoginAttempts.failuresKey(id))).isFalse();
  }

  @Test
  void failuresOlderThanTheWindowAreDroppedAndASuccessResetsTheCount() {
    UUID id = UUID.randomUUID();
    for (int i = 0; i < 4; i++) {
      attempts.recordFailure(id, NOW);
    }
    assertThat(attempts.recordFailure(id, NOW.plusSeconds(61))).isEmpty();

    assertThat(attempts.confirmSuccess(id, NOW.plusSeconds(61))).isEmpty();
    for (int i = 0; i < 4; i++) {
      assertThat(attempts.recordFailure(id, NOW.plusSeconds(62))).isEmpty();
    }
  }

  @Test
  void aSuccessThatRacesTheLockingFailureEitherResetsTheCountOrSeesTheLock() throws Exception {
    for (int round = 0; round < 50; round++) {
      UUID id = UUID.randomUUID();
      for (int i = 0; i < 4; i++) {
        attempts.recordFailure(id, NOW);
      }
      CountDownLatch start = new CountDownLatch(1);
      Callable<Optional<Duration>> fifthFailure =
          () -> {
            start.await();
            return attempts.recordFailure(id, NOW);
          };
      Callable<Optional<Duration>> success =
          () -> {
            start.await();
            return attempts.confirmSuccess(id, NOW);
          };
      var failed = pool.submit(fifthFailure);
      var confirmed = pool.submit(success);
      start.countDown();

      boolean locked = failed.get(30, TimeUnit.SECONDS).isPresent();
      assertThat(confirmed.get(30, TimeUnit.SECONDS).isPresent()).isEqualTo(locked);
      // A success never removes an active lock.
      assertThat(attempts.lockedFor(id, NOW).isPresent()).isEqualTo(locked);
    }
  }

  @Test
  void aSuccessLeavesAnActiveLockInPlace() {
    UUID id = UUID.randomUUID();
    for (int i = 0; i < 5; i++) {
      attempts.recordFailure(id, NOW);
    }
    assertThat(attempts.confirmSuccess(id, NOW).orElseThrow())
        .isBetween(Duration.ofMinutes(14), Duration.ofMinutes(15));
    assertThat(attempts.lockedFor(id, NOW)).isPresent();
  }

  @Test
  void concurrentFailuresCannotSlipUnderTheLimit() throws Exception {
    UUID id = UUID.randomUUID();
    CountDownLatch start = new CountDownLatch(1);
    List<Future<Optional<Duration>>> results = new ArrayList<>();
    for (int i = 0; i < 10; i++) {
      Callable<Optional<Duration>> failure =
          () -> {
            start.await();
            return attempts.recordFailure(id, NOW);
          };
      results.add(pool.submit(failure));
    }
    start.countDown();
    int lockedAnswers = 0;
    for (var result : results) {
      if (result.get(30, TimeUnit.SECONDS).isPresent()) {
        lockedAnswers++;
      }
    }
    // The fifth failure locks; every later one sees the lock.
    assertThat(lockedAnswers).isEqualTo(6);
    assertThat(attempts.lockedFor(id, NOW)).isPresent();
  }
}
