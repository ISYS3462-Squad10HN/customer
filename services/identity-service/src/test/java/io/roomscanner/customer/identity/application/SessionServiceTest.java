package io.roomscanner.customer.identity.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.roomscanner.customer.identity.adapters.out.crypto.AesGcmSecretSealer;
import io.roomscanner.customer.identity.adapters.out.jdbc.H2Stores;
import io.roomscanner.customer.identity.adapters.out.jdbc.JdbcRefreshSessions;
import io.roomscanner.customer.identity.adapters.out.token.JweAccessTokens;
import io.roomscanner.customer.identity.application.LocalRegistrationServiceTest.MutableClock;
import io.roomscanner.customer.identity.application.LocalSignInService.SignedIn;
import io.roomscanner.customer.identity.application.SessionFailure.Kind;
import io.roomscanner.customer.identity.application.SessionPorts.RevokedIds;
import io.roomscanner.customer.identity.application.SignInPorts.SessionIdentity;
import io.roomscanner.customer.identity.domain.RegistrationForm;
import io.roomscanner.customer.identity.domain.ShardId;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Sessions (#82) on the owned H2 stores. The revocation store is an in-memory fake. */
class SessionServiceTest {
  static final Instant START = Instant.parse("2026-12-19T03:00:00Z");
  static final Duration ACCESS = Duration.ofMinutes(15);
  static final Duration REFRESH = Duration.ofDays(7);

  H2Stores stores;
  MutableClock clock;
  MapRevokedIds revoked;
  JweAccessTokens tokens;
  SessionService sessions;
  SessionIdentity identity;
  boolean directoryDown;
  boolean shardDown;

  @BeforeEach
  void setUp() {
    stores = new H2Stores();
    clock = new MutableClock(START);
    revoked = new MapRevokedIds();
    var random = new SecureRandom();
    tokens = new JweAccessTokens(new byte[32], ACCESS, random);
    Map<ShardId, JdbcRefreshSessions> shards = new EnumMap<>(ShardId.class);
    stores.shardSources.forEach(
        (id, source) ->
            shards.put(
                id,
                new JdbcRefreshSessions(
                    JdbcClient.create(source),
                    new TransactionTemplate(new DataSourceTransactionManager(source)))));
    sessions =
        new SessionService(
            id -> {
              if (directoryDown) {
                throw new IllegalStateException("synthetic directory outage");
              }
              return stores.directory.shardOf(id);
            },
            shard -> {
              if (shardDown) {
                throw new IllegalStateException("synthetic shard outage");
              }
              return shards.get(shard);
            },
            revoked,
            tokens,
            random,
            UUID::randomUUID,
            clock,
            new SessionService.Settings(ACCESS, REFRESH, Duration.ofSeconds(10)));

    List<String> activationTokens = new ArrayList<>();
    var registration =
        new LocalRegistrationService(
            stores.directory,
            stores.shards::get,
            raw -> "h:" + raw,
            new AesGcmSecretSealer(new byte[32], random),
            (purpose, recipient, token) -> activationTokens.add(token),
            new ActivationTokens(random),
            UUID::randomUUID,
            clock,
            new LocalRegistrationService.Settings(Duration.ofHours(24), Duration.ofMinutes(10)));
    UUID id =
        registration
            .register(
                new RegistrationForm(
                    "a@example.com",
                    "+81",
                    "312345678",
                    "JP",
                    "1990-01-01",
                    null,
                    "Synthetic1!",
                    "Synthetic1!"))
            .customerId();
    registration.activate(activationTokens.getLast());
    identity = new SessionIdentity(id, "CUSTOMER", "a@example.com");
  }

  SignedIn open() {
    return sessions.open(ShardId.A, identity, "h:Synthetic1!", clock.instant());
  }

  /** The check the gateway must make on a protected route. */
  boolean accepted(SignedIn session) {
    return tokens
        .read(session.accessToken().value(), clock.instant())
        .filter(claims -> !revoked.anyRevoked(List.of(claims.sessionId(), claims.tokenId())))
        .isPresent();
  }

  int live() {
    return stores
        .shardSql(ShardId.A)
        .sql("SELECT COUNT(*) FROM refresh_session WHERE revoked_at IS NULL")
        .query(Integer.class)
        .single();
  }

  @Test
  void localSessionsWorkOnAShardWithoutTheSsoTable() {
    stores.shardSql(ShardId.A).sql("DROP TABLE sso_identity").update();

    var refreshed = sessions.refresh(open().refreshToken().value());

    assertThat(accepted(refreshed)).isTrue();
    sessions.signOut(refreshed.accessToken().value());
    assertThat(accepted(refreshed)).isFalse();
    assertThat(live()).isZero();
  }

  @Test
  void aRefreshReplacesTheTokenKeepsTheSessionAndItsEnd() {
    var first = open();
    assertThat(first.refreshToken().lifetime()).isEqualTo(REFRESH);
    clock.advance(Duration.ofHours(1));
    assertThat(accepted(first)).isFalse();

    var second = sessions.refresh(first.refreshToken().value());

    assertThat(second.identity()).isEqualTo(identity);
    assertThat(second.refreshToken().value()).isNotEqualTo(first.refreshToken().value());
    assertThat(second.refreshToken().lifetime()).isEqualTo(REFRESH.minusHours(1));
    assertThat(accepted(second)).isTrue();
    var before = tokens.read(first.accessToken().value(), START).orElseThrow();
    var after = tokens.read(second.accessToken().value(), clock.instant()).orElseThrow();
    assertThat(after.sessionId()).isEqualTo(before.sessionId());
    assertThat(after.tokenId()).isNotEqualTo(before.tokenId());
    assertThat(live()).isEqualTo(1);
  }

  @Test
  void onlyTheHashOfARefreshTokenIsStored() {
    String token = open().refreshToken().value();
    assertThat(
            stores
                .shardSql(ShardId.A)
                .sql("SELECT token_hash FROM refresh_session")
                .query(String.class)
                .single())
        .isEqualTo(ActivationTokens.hash(token));
  }

  @Test
  void aSessionEndsAtItsFixedTimeAndTheNextSignInRemovesIt() {
    var session = open();
    clock.advance(REFRESH);
    assertFailure(() -> sessions.refresh(session.refreshToken().value()), Kind.UNAUTHENTICATED);

    open();
    assertThat(
            stores
                .shardSql(ShardId.A)
                .sql("SELECT COUNT(*) FROM refresh_session")
                .query(Integer.class)
                .single())
        .isEqualTo(1);
  }

  @Test
  void aRefreshJustBeforeTheEndGivesAnAccessTokenThatEndsWithTheSession() {
    var first = open();
    clock.advance(REFRESH.minusMinutes(1));
    var second = sessions.refresh(first.refreshToken().value());
    assertThat(second.accessToken().lifetime()).isEqualTo(Duration.ofMinutes(1));
    assertThat(second.refreshToken().lifetime()).isEqualTo(Duration.ofMinutes(1));

    // The contract needs expiresInSeconds to be at least 1, even in the last fraction of a second.
    clock.advance(Duration.ofMillis(59_999));
    var last = sessions.refresh(second.refreshToken().value());
    assertThat(last.accessToken().lifetime()).isEqualTo(Duration.ofSeconds(1));
    assertThat(accepted(second)).isTrue();
    assertThat(accepted(last)).isTrue();

    clock.advance(Duration.ofMillis(1));
    assertThat(accepted(second)).isFalse();
    assertThat(accepted(last)).isFalse();
    assertFailure(() -> sessions.refresh(last.refreshToken().value()), Kind.UNAUTHENTICATED);
  }

  @Test
  void aSessionOpenedWithinASecondNeverLastsLongerThanItsLifetime() {
    clock.advance(Duration.ofMillis(700));
    var session = open();
    clock.advance(REFRESH.minusMillis(701));
    var last = sessions.refresh(session.refreshToken().value());
    clock.advance(Duration.ofMillis(1));
    assertThat(accepted(last)).isFalse();
    assertFailure(() -> sessions.refresh(last.refreshToken().value()), Kind.UNAUTHENTICATED);
  }

  @Test
  void aRefreshThatCrossesTheEndWhileWaitingForTheLockIsRefused() throws Exception {
    String token = open().refreshToken().value();
    clock.advance(REFRESH.minusSeconds(1));

    try (var pool = Executors.newSingleThreadExecutor();
        var holder = stores.shardSources.get(ShardId.A).getConnection()) {
      holder.setAutoCommit(false);
      try (var lock = holder.createStatement()) {
        lock.executeQuery("SELECT customer_id FROM customer_account FOR UPDATE");
      }
      Future<SignedIn> waiting = pool.submit(() -> sessions.refresh(token));
      awaitBlockedSession();
      clock.advance(Duration.ofSeconds(1));
      holder.commit();

      assertThatThrownBy(() -> waiting.get(30, TimeUnit.SECONDS))
          .cause()
          .isInstanceOfSatisfying(
              SessionFailure.class,
              failure -> assertThat(failure.kind()).isEqualTo(Kind.UNAUTHENTICATED));
    }
    // Refused before any change: no successor was stored and the old token was not replaced.
    assertThat(
            stores
                .shardSql(ShardId.A)
                .sql("SELECT COUNT(*) FROM refresh_session")
                .query(Integer.class)
                .single())
        .isEqualTo(1);
    assertThat(live()).isEqualTo(1);
  }

  /** Returns once H2 reports that a connection is waiting for the account row. */
  private void awaitBlockedSession() throws InterruptedException {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
    while (stores
            .shardSql(ShardId.A)
            .sql("SELECT COUNT(*) FROM INFORMATION_SCHEMA.SESSIONS WHERE BLOCKER_ID IS NOT NULL")
            .query(Integer.class)
            .single()
        == 0) {
      assertThat(System.nanoTime()).as("the refresh never waited").isLessThan(deadline);
      Thread.sleep(10);
    }
  }

  @Test
  void aRepeatWithinTheGracePeriodIsRefusedWithoutEndingTheSession() {
    var first = open();
    var second = sessions.refresh(first.refreshToken().value());
    clock.advance(Duration.ofSeconds(9));

    assertFailure(() -> sessions.refresh(first.refreshToken().value()), Kind.UNAUTHENTICATED);
    assertThat(sessions.refresh(second.refreshToken().value())).isNotNull();
  }

  @Test
  void aReplacedTokenThatComesBackLaterEndsTheWholeSession() {
    var first = open();
    var second = sessions.refresh(first.refreshToken().value());
    clock.advance(Duration.ofSeconds(10));

    // The revocation store is down: the refresh tokens still end, and the answer is 503.
    revoked.failWrites = true;
    assertFailure(() -> sessions.refresh(first.refreshToken().value()), Kind.UNAVAILABLE);
    assertThat(live()).isZero();
    revoked.failWrites = false;

    assertFailure(() -> sessions.refresh(first.refreshToken().value()), Kind.UNAUTHENTICATED);
    assertThat(accepted(second)).isFalse();
    assertFailure(() -> sessions.refresh(second.refreshToken().value()), Kind.UNAUTHENTICATED);
  }

  @Test
  void concurrentRefreshesOfOneTokenCreateOneSuccessor() throws Exception {
    String token = open().refreshToken().value();
    var start = new CountDownLatch(1);
    int rotated = 0;
    try (var pool = Executors.newFixedThreadPool(8)) {
      List<Future<Boolean>> results = new ArrayList<>();
      for (int i = 0; i < 8; i++) {
        Callable<Boolean> attempt =
            () -> {
              start.await();
              try {
                sessions.refresh(token);
                return true;
              } catch (SessionFailure refused) {
                assertThat(refused.kind()).isEqualTo(Kind.UNAUTHENTICATED);
                return false;
              }
            };
        results.add(pool.submit(attempt));
      }
      start.countDown();
      for (var result : results) {
        rotated += result.get(30, TimeUnit.SECONDS) ? 1 : 0;
      }
    }
    assertThat(rotated).isEqualTo(1);
    assertThat(live()).isEqualTo(1);
  }

  @Test
  void signOutRevokesEveryTokenOfThisSessionOnly() {
    var first = open();
    var second = sessions.refresh(first.refreshToken().value());
    var otherDevice = open();

    sessions.signOut(second.accessToken().value());

    assertThat(accepted(first)).isFalse();
    assertThat(accepted(second)).isFalse();
    assertFailure(() -> sessions.refresh(second.refreshToken().value()), Kind.UNAUTHENTICATED);
    assertFailure(() -> sessions.signOut(second.accessToken().value()), Kind.UNAUTHENTICATED);
    assertFailure(() -> sessions.signOut(first.accessToken().value()), Kind.UNAUTHENTICATED);
    assertThat(accepted(otherDevice)).isTrue();
    assertThat(sessions.refresh(otherDevice.refreshToken().value())).isNotNull();
    // Kept longer than any access token of the session can live.
    assertThat(revoked.lifetimes.values()).allMatch(kept -> kept.compareTo(ACCESS) > 0);
  }

  @Test
  void aFailedSignOutIsNeverReportedAsSuccessAndCanBeRepeated() {
    var session = open();
    String access = session.accessToken().value();

    revoked.down = true;
    assertFailure(() -> sessions.signOut(access), Kind.UNAVAILABLE);
    revoked.down = false;
    directoryDown = true;
    assertFailure(() -> sessions.signOut(access), Kind.UNAVAILABLE);
    directoryDown = false;
    shardDown = true;
    assertFailure(() -> sessions.signOut(access), Kind.UNAVAILABLE);
    shardDown = false;
    assertThat(live()).isEqualTo(1);
    revoked.failWrites = true;
    assertFailure(() -> sessions.signOut(access), Kind.UNAVAILABLE);
    revoked.failWrites = false;
    assertThat(live()).isZero();

    sessions.signOut(access);
    assertThat(accepted(session)).isFalse();
  }

  @Test
  void anAccessTokenNamesItsCustomerUntilItEnds() {
    var session = open();
    String access = session.accessToken().value();
    assertThat(sessions.authenticate(access)).isEqualTo(identity.customerId());

    revoked.down = true;
    assertFailure(() -> sessions.authenticate(access), Kind.UNAVAILABLE);
    revoked.down = false;
    assertFailure(() -> sessions.authenticate(null), Kind.UNAUTHENTICATED);
    assertFailure(
        () -> sessions.authenticate(session.refreshToken().value()), Kind.UNAUTHENTICATED);

    String expired = open().accessToken().value();
    sessions.signOut(access);
    assertFailure(() -> sessions.authenticate(access), Kind.UNAUTHENTICATED);
    clock.advance(ACCESS);
    assertFailure(() -> sessions.authenticate(expired), Kind.UNAUTHENTICATED);
  }

  @Test
  void aStoreOutageFailsTheRefreshWithoutUsingUpTheToken() {
    String token = open().refreshToken().value();

    revoked.down = true;
    assertFailure(() -> sessions.refresh(token), Kind.UNAVAILABLE);
    revoked.down = false;
    directoryDown = true;
    assertFailure(() -> sessions.refresh(token), Kind.UNAVAILABLE);
    directoryDown = false;
    shardDown = true;
    assertFailure(() -> sessions.refresh(token), Kind.UNAVAILABLE);
    shardDown = false;

    assertThat(sessions.refresh(token)).isNotNull();
  }

  @Test
  void unknownAndMalformedCredentialsAreRefused() {
    var session = open();
    String token = session.refreshToken().value();
    String secret = token.substring(token.indexOf('.'));

    for (String bad :
        new String[] {
          null,
          "",
          "not-a-token",
          UUID.randomUUID() + secret,
          identity.customerId() + "." + "A".repeat(43)
        }) {
      assertFailure(() -> sessions.refresh(bad), Kind.UNAUTHENTICATED);
    }
    assertFailure(() -> sessions.signOut(null), Kind.UNAUTHENTICATED);
    assertFailure(() -> sessions.signOut(token), Kind.UNAUTHENTICATED);
    clock.advance(ACCESS);
    assertFailure(() -> sessions.signOut(session.accessToken().value()), Kind.UNAUTHENTICATED);
  }

  @Test
  void anAccountThatIsNoLongerActiveCannotRefresh() {
    String token = open().refreshToken().value();
    stores
        .shardSql(ShardId.A)
        .sql("UPDATE customer_account SET status = 'PENDING_ACTIVATION'")
        .update();
    assertFailure(() -> sessions.refresh(token), Kind.UNAUTHENTICATED);
  }

  @Test
  void aRefreshUsesTheAccountsCurrentRole() {
    String token = open().refreshToken().value();
    stores.shardSql(ShardId.A).sql("UPDATE customer_account SET role = 'ADMIN'").update();
    assertThat(sessions.refresh(token).identity().role()).isEqualTo("ADMIN");
  }

  @Test
  void rejectsUnsafeSettings() {
    assertThatThrownBy(() -> new SessionService.Settings(ACCESS, ACCESS, Duration.ZERO))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new SessionService.Settings(Duration.ZERO, REFRESH, Duration.ZERO))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new SessionService.Settings(ACCESS, REFRESH, Duration.ofSeconds(-1)))
        .isInstanceOf(IllegalArgumentException.class);
  }

  static void assertFailure(Runnable call, Kind kind) {
    assertThatThrownBy(call::run)
        .isInstanceOfSatisfying(
            SessionFailure.class, failure -> assertThat(failure.kind()).isEqualTo(kind));
  }

  static final class MapRevokedIds implements RevokedIds {
    final Map<UUID, Duration> lifetimes = new HashMap<>();
    volatile boolean down;
    volatile boolean failWrites;

    @Override
    public synchronized boolean anyRevoked(List<UUID> ids) {
      check(down);
      return ids.stream()
          .map(lifetimes::get)
          .map(Optional::ofNullable)
          .anyMatch(Optional::isPresent);
    }

    @Override
    public synchronized void revoke(List<UUID> ids, Duration lifetime) {
      check(down || failWrites);
      ids.forEach(id -> lifetimes.put(id, lifetime));
    }

    private static void check(boolean failing) {
      if (failing) {
        throw new IllegalStateException("synthetic revocation store outage");
      }
    }
  }
}
