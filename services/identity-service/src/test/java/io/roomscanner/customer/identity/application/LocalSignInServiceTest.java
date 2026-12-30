package io.roomscanner.customer.identity.application;

import static org.assertj.core.api.Assertions.assertThat;

import io.roomscanner.customer.identity.adapters.out.crypto.AesGcmSecretSealer;
import io.roomscanner.customer.identity.adapters.out.jdbc.H2Stores;
import io.roomscanner.customer.identity.application.LocalRegistrationServiceTest.MutableClock;
import io.roomscanner.customer.identity.application.LocalSignInService.SignInRequest;
import io.roomscanner.customer.identity.application.ProfilePorts.StoredProfile;
import io.roomscanner.customer.identity.application.RegistrationPorts.Identifier;
import io.roomscanner.customer.identity.application.SignInFailure.Kind;
import io.roomscanner.customer.identity.application.SignInPorts.CredentialStore;
import io.roomscanner.customer.identity.application.SignInPorts.IssuedToken;
import io.roomscanner.customer.identity.application.SignInPorts.LoginAttempts;
import io.roomscanner.customer.identity.application.SignInPorts.Route;
import io.roomscanner.customer.identity.application.SignInPorts.RouteCache;
import io.roomscanner.customer.identity.domain.RegistrationForm;
import io.roomscanner.customer.identity.domain.ShardId;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** Local sign-in (#77) on the owned H2 stores. The cache and lockout are in-memory fakes. */
class LocalSignInServiceTest {
  static final Instant START = Instant.parse("2026-12-18T03:00:00Z");
  static final String PASSWORD = "Synthetic1!";

  H2Stores stores;
  MutableClock clock;
  MapRouteCache cache;
  WindowAttempts attempts;
  List<ShardId> shardReads;
  List<String> verified;
  List<String> activationTokens;
  boolean directoryDown;
  Set<ShardId> shardsDown;
  boolean sessionStoreDown;
  boolean passwordChanged;
  List<ShardId> openedOn;
  Runnable whileVerifying;

  /** Runs instead of finding the account in the shard that was asked. */
  Runnable whileAway;

  LocalRegistrationService registration;
  LocalSignInService signIn;

  @BeforeEach
  void setUp() {
    stores = new H2Stores();
    clock = new MutableClock(START);
    cache = new MapRouteCache();
    attempts = new WindowAttempts();
    shardReads = Collections.synchronizedList(new ArrayList<>());
    verified = new ArrayList<>();
    openedOn = new ArrayList<>();
    shardsDown = EnumSet.noneOf(ShardId.class);
    activationTokens = new ArrayList<>();
    var random = new SecureRandom();
    registration =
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
    signIn =
        new LocalSignInService(
            cache,
            (type, key) -> {
              if (directoryDown) {
                throw new IllegalStateException("synthetic directory outage");
              }
              return stores.directory.find(type, key);
            },
            shard ->
                (CredentialStore)
                    id -> {
                      shardReads.add(shard);
                      if (shardsDown.contains(shard)) {
                        throw new IllegalStateException("synthetic shard outage");
                      }
                      if (whileAway != null) {
                        whileAway.run();
                        return Optional.empty();
                      }
                      return stores.shards.get(shard).credentials(id);
                    },
            (raw, hash) -> {
              verified.add(hash);
              if (whileVerifying != null && hash.equals("h:" + raw)) {
                Runnable overlap = whileVerifying;
                whileVerifying = null;
                overlap.run();
              }
              return hash.equals("h:" + raw);
            },
            () -> "decoy-hash",
            attempts,
            (shard, identity, passwordHash, now) -> {
              if (passwordChanged) {
                throw new SessionFailure(SessionFailure.Kind.UNAUTHENTICATED, null);
              }
              if (sessionStoreDown) {
                throw new IllegalStateException("synthetic session store outage");
              }
              openedOn.add(shard);
              return new LocalSignInService.SignedIn(
                  new IssuedToken("token-for-" + identity.customerId(), Duration.ofMinutes(15)),
                  new IssuedToken("refresh-for-" + identity.customerId(), Duration.ofDays(7)),
                  identity);
            },
            clock);
  }

  UUID registerActive(String email, String number, String country) {
    UUID id = registerPending(email, number, country);
    registration.activate(activationTokens.getLast());
    return id;
  }

  UUID registerPending(String email, String number, String country) {
    return registration
        .register(
            new RegistrationForm(
                email, "+84", number, country, "1998-04-12", null, PASSWORD, PASSWORD))
        .customerId();
  }

  @Test
  void anActivatedAccountSignsInWithEitherIdentifierFromItsOwnShardOnly() {
    UUID id = registerActive("Minh@Example.com", "912345678", "KR");

    var byEmail = signIn.signIn(SignInRequest.byEmail("minh@EXAMPLE.com", PASSWORD));
    var byPhone = signIn.signIn(SignInRequest.byPhone("+84", "912345678", PASSWORD));

    assertThat(byEmail.identity().customerId()).isEqualTo(id);
    assertThat(byEmail.identity().role()).isEqualTo("CUSTOMER");
    assertThat(byEmail.identity().email()).isEqualTo("minh@example.com");
    assertThat(byEmail.accessToken().value()).isEqualTo("token-for-" + id);
    assertThat(byPhone.identity().customerId()).isEqualTo(id);
    assertThat(shardReads).containsOnly(ShardId.B);
    assertThat(openedOn).containsExactly(ShardId.B, ShardId.B);
  }

  @Test
  void aRouteCacheMissUsesTheDirectoryThenTheCache() {
    UUID id = registerActive("a@example.com", "111", "JP");

    signIn.signIn(SignInRequest.byEmail("a@example.com", PASSWORD));
    assertThat(cache.entries).containsEntry("EMAIL:a@example.com", new Route(id, ShardId.A));

    directoryDown = true;
    assertThat(
            signIn.signIn(SignInRequest.byEmail("a@example.com", PASSWORD)).identity().customerId())
        .isEqualTo(id);
    assertThat(shardReads).containsOnly(ShardId.A);
  }

  @Test
  void aRouteNeverAuthenticatesAndAStaleRouteFallsBackToTheDirectory() {
    UUID victim = registerActive("victim@example.com", "111", "JP");
    UUID other = registerActive("other@example.com", "222", "KR");

    // A poisoned entry sends other@ to the victim's account: the shard's email must match.
    cache.entries.put("EMAIL:other@example.com", new Route(victim, ShardId.A));
    var signedIn = signIn.signIn(SignInRequest.byEmail("other@example.com", PASSWORD));

    assertThat(signedIn.identity().customerId()).isEqualTo(other);
    assertThat(cache.entries).containsEntry("EMAIL:other@example.com", new Route(other, ShardId.B));

    // An entry for a number that nobody has any more is dropped.
    cache.entries.put("PHONE:+84333", new Route(victim, ShardId.A));
    assertFailure(SignInRequest.byPhone("+84", "333", PASSWORD), Kind.REJECTED);
    assertThat(cache.entries).doesNotContainKey("PHONE:+84333");
  }

  void move(UUID id, ShardId from, ShardId to) {
    var stored = stores.profiles.get(from).find(id).orElseThrow();
    var edited =
        new StoredProfile(
            id,
            stored.email(),
            stored.authMethod(),
            stored.phone(),
            to == ShardId.B ? "KR" : "JP",
            stored.birthday(),
            stored.passportNumberSealed(),
            stored.version(),
            stored.moving());
    assertThat(stores.moves(clock).move(from, to, edited)).isTrue();
  }

  /** The cache still names the shard that the account has left, and that shard is down (#97). */
  @ParameterizedTest
  @CsvSource({"JP, A, B", "KR, B, A"})
  void anAccountThatMovedSignsInWhileItsFormerShardIsDown(
      String country, ShardId former, ShardId now) {
    UUID id = registerActive("a@example.com", "111", country);
    List<SignInRequest> requests =
        List.of(
            SignInRequest.byEmail("a@example.com", PASSWORD),
            SignInRequest.byPhone("+84", "111", PASSWORD));
    requests.forEach(signIn::signIn);
    var stale = Map.copyOf(cache.entries);
    assertThat(stale.values()).containsExactly(new Route(id, former), new Route(id, former));
    move(id, former, now);
    shardsDown.add(former);
    openedOn.clear();

    for (var request : requests) {
      assertThat(signIn.signIn(request).identity().customerId()).isEqualTo(id);
    }
    assertThat(openedOn).containsExactly(now, now);
    assertThat(cache.entries.values()).containsExactly(new Route(id, now), new Route(id, now));

    // When the shard that has the account is down too, nobody is told that it does not exist.
    shardsDown.add(now);
    cache.entries.putAll(stale);
    requests.forEach(request -> assertFailure(request, Kind.UNAVAILABLE));
  }

  @Test
  void aShardThatIsDownIsNotAskedTwiceForAnAccountThatIsStillThere() {
    registerActive("a@example.com", "111", "JP");
    signIn.signIn(SignInRequest.byEmail("a@example.com", PASSWORD));
    shardReads.clear();
    shardsDown.add(ShardId.A);

    assertFailure(SignInRequest.byEmail("a@example.com", PASSWORD), Kind.UNAVAILABLE);

    assertThat(shardReads).containsExactly(ShardId.A);
  }

  /** For example a registration that has reserved the email address, but stored no account. */
  @Test
  void anAccountThatIsNotInItsShardLooksLikeAnUnknownOne() {
    registerActive("a@example.com", "111", "JP");
    whileAway = () -> {};

    assertFailure(SignInRequest.byEmail("a@example.com", PASSWORD), Kind.REJECTED);

    assertThat(verified).containsExactly("decoy-hash");
    // Asked again after the directory has named it, because an account can be on its way (#97).
    assertThat(shardReads).containsExactly(ShardId.A, ShardId.A);
  }

  @Test
  void anAccountThatIsSomewhereElseEveryTimeIsUnavailableAndNotUnknown() {
    registerActive("a@example.com", "111", "JP");
    whileAway =
        () ->
            stores
                .directorySql()
                .sql(
                    "UPDATE account_route SET shard_id = CASE shard_id WHEN 'A' THEN 'B' ELSE 'A' END")
                .update();

    assertFailure(SignInRequest.byEmail("a@example.com", PASSWORD), Kind.UNAVAILABLE);

    assertThat(verified).isEmpty();
  }

  @Test
  void aRouteCacheOutageStillSignsInThroughTheDirectory() {
    UUID id = registerActive("a@example.com", "111", "JP");
    cache.down = true;
    assertThat(
            signIn.signIn(SignInRequest.byEmail("a@example.com", PASSWORD)).identity().customerId())
        .isEqualTo(id);
  }

  @Test
  void anUnknownIdentifierAndAWrongPasswordLookTheSameAndBothCostAHashCheck() {
    registerActive("a@example.com", "111", "JP");

    assertFailure(SignInRequest.byEmail("nobody@example.com", PASSWORD), Kind.REJECTED);
    assertFailure(SignInRequest.byPhone("+84", "999", PASSWORD), Kind.REJECTED);
    assertFailure(SignInRequest.byEmail("a@example.com", "Wrong1!pass"), Kind.REJECTED);

    assertThat(verified).containsExactly("decoy-hash", "decoy-hash", "h:" + PASSWORD);
    assertThat(shardReads).containsExactly(ShardId.A);
  }

  @Test
  void aPendingAccountIsRefusedOnlyAfterTheRightPassword() {
    registerPending("a@example.com", "111", "JP");

    assertFailure(SignInRequest.byEmail("a@example.com", "Wrong1!pass"), Kind.REJECTED);
    assertFailure(SignInRequest.byEmail("a@example.com", PASSWORD), Kind.NOT_ACTIVATED);

    registration.activate(activationTokens.getLast());
    assertThat(signIn.signIn(SignInRequest.byEmail("a@example.com", PASSWORD))).isNotNull();
  }

  @Test
  void fiveMixedEmailAndPhoneFailuresWithinAMinuteLockTheAccountForFifteenMinutes() {
    registerActive("a@example.com", "111", "JP");
    for (int i = 0; i < 4; i++) {
      var request =
          i % 2 == 0
              ? SignInRequest.byEmail("a@example.com", "Wrong1!pass")
              : SignInRequest.byPhone("+84", "111", "Wrong1!pass");
      assertFailure(request, Kind.REJECTED);
      clock.advance(Duration.ofSeconds(10));
    }
    var fifth = assertFailure(SignInRequest.byPhone("+84", "111", "Wrong1!pass"), Kind.LOCKED);
    assertThat(fifth.retryAfter()).contains(Duration.ofMinutes(15));

    // Locked: even the right password is refused, through either identifier.
    var locked = assertFailure(SignInRequest.byEmail("a@example.com", PASSWORD), Kind.LOCKED);
    assertThat(locked.retryAfter()).contains(Duration.ofMinutes(15));

    clock.advance(Duration.ofMinutes(15));
    assertThat(signIn.signIn(SignInRequest.byPhone("+84", "111", PASSWORD))).isNotNull();
  }

  @Test
  void failuresOutsideTheSixtySecondWindowDoNotLockAndSuccessClearsTheCount() {
    registerActive("a@example.com", "111", "JP");
    for (int i = 0; i < 4; i++) {
      assertFailure(SignInRequest.byEmail("a@example.com", "Wrong1!pass"), Kind.REJECTED);
    }
    clock.advance(Duration.ofSeconds(61));
    assertFailure(SignInRequest.byEmail("a@example.com", "Wrong1!pass"), Kind.REJECTED);

    signIn.signIn(SignInRequest.byEmail("a@example.com", PASSWORD));
    for (int i = 0; i < 4; i++) {
      assertFailure(SignInRequest.byEmail("a@example.com", "Wrong1!pass"), Kind.REJECTED);
    }
  }

  @Test
  void failuresOnOneAccountNeverLockAnother() {
    registerActive("a@example.com", "111", "JP");
    UUID other = registerActive("b@example.com", "222", "JP");
    for (int i = 0; i < 5; i++) {
      signInQuietly(SignInRequest.byEmail("a@example.com", "Wrong1!pass"));
    }
    assertThat(
            signIn.signIn(SignInRequest.byEmail("b@example.com", PASSWORD)).identity().customerId())
        .isEqualTo(other);
  }

  @Test
  void storeOutagesFailClosedAndNeverGrantAccess() {
    registerActive("a@example.com", "111", "JP");

    directoryDown = true;
    assertFailure(SignInRequest.byEmail("a@example.com", PASSWORD), Kind.UNAVAILABLE);
    directoryDown = false;

    shardsDown.add(ShardId.A);
    assertFailure(SignInRequest.byEmail("a@example.com", PASSWORD), Kind.UNAVAILABLE);
    shardsDown.clear();

    sessionStoreDown = true;
    assertFailure(SignInRequest.byEmail("a@example.com", PASSWORD), Kind.UNAVAILABLE);
    sessionStoreDown = false;

    attempts.down = true;
    assertFailure(SignInRequest.byEmail("a@example.com", PASSWORD), Kind.UNAVAILABLE);
    assertFailure(SignInRequest.byEmail("a@example.com", "Wrong1!pass"), Kind.UNAVAILABLE);
  }

  @Test
  void aLockThatStartsWhileTheRightPasswordIsVerifiedStillRefusesIt() {
    registerActive("a@example.com", "111", "JP");
    // The overlapping failures finish after the first lock check and before the final one.
    whileVerifying =
        () -> {
          for (int i = 0; i < 5; i++) {
            signInQuietly(SignInRequest.byPhone("+84", "111", "Wrong1!pass"));
          }
          clock.advance(Duration.ofSeconds(1));
        };

    var refused = assertFailure(SignInRequest.byEmail("a@example.com", PASSWORD), Kind.LOCKED);

    assertThat(whileVerifying).as("the failures overlapped").isNull();
    assertThat(refused.retryAfter()).contains(Duration.ofMinutes(15).minusSeconds(1));
    // The refused sign-in left the lock in place.
    assertFailure(SignInRequest.byEmail("a@example.com", PASSWORD), Kind.LOCKED);
    clock.advance(Duration.ofMinutes(15));
    assertThat(signIn.signIn(SignInRequest.byEmail("a@example.com", PASSWORD))).isNotNull();
  }

  @Test
  void anOutageOfTheFinalLockCheckIsUnavailableAndGrantsNothing() {
    registerActive("a@example.com", "111", "JP");
    whileVerifying = () -> attempts.down = true;
    assertFailure(SignInRequest.byEmail("a@example.com", PASSWORD), Kind.UNAVAILABLE);
    attempts.down = false;
    assertThat(signIn.signIn(SignInRequest.byEmail("a@example.com", PASSWORD))).isNotNull();
  }

  @Test
  void aPasswordChangedWhileItWasBeingVerifiedIsAWrongPassword() {
    registerActive("a@example.com", "111", "JP");
    passwordChanged = true;
    assertFailure(SignInRequest.byEmail("a@example.com", PASSWORD), Kind.REJECTED);
  }

  @Test
  void malformedRequestsAreRejectedWithoutTouchingAnyStore() {
    assertFailure(SignInRequest.byEmail("not-an-email", PASSWORD), Kind.REJECTED);
    assertFailure(SignInRequest.byPhone("84", "111", PASSWORD), Kind.REJECTED);
    assertFailure(new SignInRequest("a@example.com", "+84", "111", PASSWORD), Kind.REJECTED);
    assertFailure(SignInRequest.byEmail("a@example.com", ""), Kind.REJECTED);
    assertFailure(SignInRequest.byEmail("a@example.com", null), Kind.REJECTED);
    assertThat(shardReads).isEmpty();
    assertThat(SignInRequest.byEmail("a@example.com", PASSWORD).toString())
        .doesNotContain("a@example.com")
        .doesNotContain(PASSWORD);
  }

  private SignInFailure assertFailure(SignInRequest request, Kind kind) {
    try {
      signIn.signIn(request);
    } catch (SignInFailure failure) {
      assertThat(failure.kind()).isEqualTo(kind);
      return failure;
    }
    throw new AssertionError("expected " + kind);
  }

  private void signInQuietly(SignInRequest request) {
    try {
      signIn.signIn(request);
    } catch (SignInFailure ignored) {
      // Expected.
    }
  }

  static final class MapRouteCache implements RouteCache {
    final Map<String, Route> entries = new ConcurrentHashMap<>();
    volatile boolean down;

    @Override
    public Optional<Route> find(Identifier type, String key) {
      check();
      return Optional.ofNullable(entries.get(type + ":" + key));
    }

    @Override
    public void remember(Identifier type, String key, Route route) {
      check();
      entries.put(type + ":" + key, route);
    }

    @Override
    public void forget(Identifier type, String key) {
      check();
      entries.remove(type + ":" + key);
    }

    private void check() {
      if (down) {
        throw new IllegalStateException("synthetic cache outage");
      }
    }
  }

  /** The same window and lock rules as the Redis script, in memory. */
  static final class WindowAttempts implements LoginAttempts {
    private final Map<UUID, Deque<Instant>> failures = new HashMap<>();
    private final Map<UUID, Instant> locks = new HashMap<>();
    volatile boolean down;

    @Override
    public Optional<Duration> lockedFor(UUID customerId, Instant now) {
      check();
      Instant until = locks.get(customerId);
      return until != null && now.isBefore(until)
          ? Optional.of(Duration.between(now, until))
          : Optional.empty();
    }

    @Override
    public Optional<Duration> recordFailure(UUID customerId, Instant now) {
      check();
      Deque<Instant> window = failures.computeIfAbsent(customerId, id -> new ArrayDeque<>());
      while (!window.isEmpty() && !window.peekFirst().isAfter(now.minusSeconds(60))) {
        window.removeFirst();
      }
      window.addLast(now);
      if (window.size() >= 5) {
        window.clear();
        locks.put(customerId, now.plus(Duration.ofMinutes(15)));
        return Optional.of(Duration.ofMinutes(15));
      }
      return Optional.empty();
    }

    @Override
    public Optional<Duration> confirmSuccess(UUID customerId, Instant now) {
      Optional<Duration> lock = lockedFor(customerId, now);
      if (lock.isEmpty()) {
        failures.remove(customerId);
      }
      return lock;
    }

    @Override
    public void clear(UUID customerId) {
      check();
      failures.remove(customerId);
      locks.remove(customerId);
    }

    private void check() {
      if (down) {
        throw new IllegalStateException("synthetic lockout store outage");
      }
    }
  }
}
