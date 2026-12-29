package io.roomscanner.customer.identity.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.awaitility.Awaitility.await;

import io.roomscanner.customer.identity.adapters.out.crypto.AesGcmSecretSealer;
import io.roomscanner.customer.identity.adapters.out.jdbc.H2Stores;
import io.roomscanner.customer.identity.adapters.out.jdbc.JdbcPasswordResets;
import io.roomscanner.customer.identity.adapters.out.jdbc.JdbcRefreshSessions;
import io.roomscanner.customer.identity.adapters.out.token.JweAccessTokens;
import io.roomscanner.customer.identity.application.AccountMovePorts.AccountCopy;
import io.roomscanner.customer.identity.application.AccountMovePorts.LoginKey;
import io.roomscanner.customer.identity.application.AccountMovePorts.MovableAccounts;
import io.roomscanner.customer.identity.application.AccountMovePorts.Move;
import io.roomscanner.customer.identity.application.AccountMovePorts.MoveJournal;
import io.roomscanner.customer.identity.application.AccountMovePorts.OpenMove;
import io.roomscanner.customer.identity.application.AccountMovePorts.Phase;
import io.roomscanner.customer.identity.application.LocalRegistrationServiceTest.MutableClock;
import io.roomscanner.customer.identity.application.LocalSignInService.SignInRequest;
import io.roomscanner.customer.identity.application.LocalSignInService.SignedIn;
import io.roomscanner.customer.identity.application.LocalSignInServiceTest.MapRouteCache;
import io.roomscanner.customer.identity.application.LocalSignInServiceTest.WindowAttempts;
import io.roomscanner.customer.identity.application.PasswordResetPorts.ConfirmFailure;
import io.roomscanner.customer.identity.application.ProfilePorts.StoredProfile;
import io.roomscanner.customer.identity.application.SessionServiceTest.MapRevokedIds;
import io.roomscanner.customer.identity.application.SignInPorts.Route;
import io.roomscanner.customer.identity.domain.ProfilePolicy.Details;
import io.roomscanner.customer.identity.domain.ProfilePolicy.Edit;
import io.roomscanner.customer.identity.domain.ProfilePolicy.Phone;
import io.roomscanner.customer.identity.domain.RegistrationForm;
import io.roomscanner.customer.identity.domain.ShardId;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.logging.Logger;
import java.util.logging.SimpleFormatter;
import java.util.logging.StreamHandler;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Moves of an account to the other shard (#97) on the owned H2 stores, with the real profile,
 * sign-in, session and password reset services around them. Every step can fail, lose its answer or
 * be overtaken by recovery. Synthetic data.
 */
class AccountMoveServiceTest {
  // With a fraction of a second, so that a copy that loses it is noticed.
  static final Instant START = Instant.parse("2026-12-29T03:00:00.123456Z");
  static final Duration SETTLE_AFTER = Duration.ofSeconds(30);
  static final Duration SETTLE_PHONE_AFTER = Duration.ofMinutes(2);
  static final String EMAIL = "a@example.com";
  static final String PASSWORD = "Synthetic1!";
  static final String PASSPORT = "P1234567";
  static final Phone OLD = new Phone("+81", "312345678");
  static final Phone NEW = new Phone("+82", "1012345678");
  static final List<String> TABLES =
      List.of("customer_account", "sso_identity", "refresh_session", "one_time_token", "outbox");

  /** The calls of a move in their order. UNFREEZE and DISCARD take the place of OPEN and REMOVE. */
  enum Step {
    START,
    FREEZE,
    COPY,
    SWITCH,
    DECIDE,
    OPEN,
    REMOVE,
    UNFREEZE,
    DISCARD,
    END
  }

  /** The place of a hook. A hook after a step finds its work done, and can only lose the answer. */
  record At(boolean before, Step step) {
    @Override
    public String toString() {
      return (before ? "before " : "after ") + step;
    }
  }

  final Map<At, Runnable> hooks = new ConcurrentHashMap<>();
  final Set<ShardId> asked = ConcurrentHashMap.newKeySet();

  /** How often each thread has looked for the account. A request that was refused looks again. */
  final Map<Thread, Integer> routeReads = new ConcurrentHashMap<>();

  final List<String> mailed = new ArrayList<>();
  final AtomicReference<Runnable> beforeRouteRead = new AtomicReference<>();
  final AtomicReference<Runnable> afterRouteRead = new AtomicReference<>();

  H2Stores stores;
  MutableClock clock;
  MapRouteCache routes;
  MapRevokedIds revoked;
  LocalRegistrationService registration;
  SessionService sessions;
  LocalSignInService signIn;
  PasswordResetService resets;
  AccountMoveService moves;
  CustomerProfileService profiles;
  UUID customer;

  @BeforeEach
  void setUp() {
    stores = new H2Stores();
    clock = new MutableClock(START);
    routes = new MapRouteCache();
    var random = new SecureRandom();
    var sealer = new AesGcmSecretSealer(new byte[32], random);
    var attempts = new WindowAttempts();
    revoked = new MapRevokedIds();
    registration =
        new LocalRegistrationService(
            stores.directory,
            stores.shards::get,
            raw -> "h:" + raw,
            sealer,
            (purpose, recipient, token) -> mailed.add(token),
            new ActivationTokens(random),
            UUID::randomUUID,
            clock,
            new LocalRegistrationService.Settings(Duration.ofHours(24), Duration.ofMinutes(10)));
    sessions =
        new SessionService(
            this::shardOf,
            shard -> new JdbcRefreshSessions(stores.shardSql(ask(shard)), transactions(shard)),
            revoked,
            new JweAccessTokens(new byte[32], Duration.ofMinutes(15), random),
            random,
            UUID::randomUUID,
            clock,
            new SessionService.Settings(
                Duration.ofMinutes(15), Duration.ofDays(7), Duration.ofSeconds(10)));
    signIn =
        new LocalSignInService(
            routes,
            (type, key) -> {
              run(beforeRouteRead.getAndSet(null));
              var route = stores.directory.find(type, key);
              run(afterRouteRead.getAndSet(null));
              return route;
            },
            shard -> stores.shards.get(ask(shard)),
            (raw, hash) -> hash.equals("h:" + raw),
            () -> "decoy-hash",
            attempts,
            sessions,
            clock);
    resets =
        new PasswordResetService(
            email -> {
              var route = stores.directory.locate(email);
              run(afterRouteRead.getAndSet(null));
              return route;
            },
            shard -> {
              routeReads.merge(Thread.currentThread(), 1, Integer::sum);
              return new JdbcPasswordResets(stores.shardSql(shard), transactions(shard));
            },
            raw -> "h:" + raw,
            sealer,
            new ActivationTokens(random),
            attempts,
            revoked,
            UUID::randomUUID,
            clock,
            new PasswordResetService.Settings(Duration.ofHours(1), Duration.ofMinutes(15)));
    moves =
        new AccountMoveService(
            new HookedJournal(),
            stores.directory,
            HookedShard::new,
            routes::forget,
            UUID::randomUUID,
            clock,
            SETTLE_AFTER);
    profiles =
        new CustomerProfileService(
            this::shardOf,
            stores.phoneClaims,
            shard -> stores.profiles.get(ask(shard)),
            moves,
            sealer,
            UUID::randomUUID,
            clock,
            SETTLE_PHONE_AFTER);
    customer = register(EMAIL, OLD, "JP");
  }

  TransactionTemplate transactions(ShardId shard) {
    return new TransactionTemplate(
        new DataSourceTransactionManager(stores.shardSources.get(shard)));
  }

  Optional<ShardId> shardOf(UUID id) {
    routeReads.merge(Thread.currentThread(), 1, Integer::sum);
    run(beforeRouteRead.getAndSet(null));
    var shard = stores.directory.shardOf(id);
    run(afterRouteRead.getAndSet(null));
    return shard;
  }

  ShardId ask(ShardId shard) {
    asked.add(shard);
    return shard;
  }

  <T> T at(Step step, Supplier<T> call) {
    run(hooks.get(new At(true, step)));
    T answer = call.get();
    run(hooks.get(new At(false, step)));
    return answer;
  }

  static void run(Runnable hook) {
    if (hook != null) {
      hook.run();
    }
  }

  final class HookedJournal implements MoveJournal {
    @Override
    public boolean start(Move move, Instant now) {
      return at(Step.START, () -> stores.moveJournal.start(move, now));
    }

    @Override
    public boolean switchRoute(Move move, Instant now) {
      return at(Step.SWITCH, () -> stores.moveJournal.switchRoute(move, now));
    }

    @Override
    public Optional<Phase> decide(UUID moveId) {
      return at(Step.DECIDE, () -> stores.moveJournal.decide(moveId));
    }

    @Override
    public void end(UUID moveId) {
      at(
          Step.END,
          () -> {
            stores.moveJournal.end(moveId);
            return null;
          });
    }

    @Override
    public List<OpenMove> unfinished(Instant startedBy, OpenMove after, int limit) {
      return stores.moveJournal.unfinished(startedBy, after, limit);
    }

    @Override
    public List<LoginKey> loginKeys(UUID customerId) {
      return stores.moveJournal.loginKeys(customerId);
    }
  }

  final class HookedShard implements MovableAccounts {
    private final MovableAccounts shard;

    HookedShard(ShardId id) {
      this.shard = stores.movable.get(id);
    }

    @Override
    public Optional<AccountCopy> freeze(Move move, int version) {
      return at(Step.FREEZE, () -> shard.freeze(move, version));
    }

    @Override
    public boolean copy(Move move, AccountCopy account, StoredProfile edited, Instant now) {
      return at(Step.COPY, () -> shard.copy(move, account, edited, now));
    }

    @Override
    public boolean open(Move move) {
      return at(Step.OPEN, () -> shard.open(move));
    }

    @Override
    public void remove(Move move) {
      at(
          Step.REMOVE,
          () -> {
            shard.remove(move);
            return null;
          });
    }

    @Override
    public void unfreeze(Move move) {
      at(
          Step.UNFREEZE,
          () -> {
            shard.unfreeze(move);
            return null;
          });
    }

    @Override
    public void discard(Move move, Instant now) {
      at(
          Step.DISCARD,
          () -> {
            shard.discard(move, now);
            return null;
          });
    }
  }

  void fail(At place) {
    hooks.put(
        place,
        () -> {
          throw new IllegalStateException(
              "synthetic failure " + place + " for " + customer + " " + EMAIL + " " + OLD.key(),
              new IllegalArgumentException(PASSPORT));
        });
  }

  UUID register(String email, Phone phone, String country) {
    UUID id =
        registration
            .register(
                new RegistrationForm(
                    email,
                    phone.dialCode(),
                    phone.number(),
                    country,
                    "1990-01-01",
                    PASSPORT,
                    PASSWORD,
                    PASSWORD))
            .customerId();
    registration.activate(mailed.getLast());
    return id;
  }

  static Edit to(String country) {
    return new Edit(null, country, null, false, null);
  }

  static Edit birthday(String birthday) {
    return new Edit(null, null, birthday, false, null);
  }

  Details saved() {
    return profiles.read(customer).details();
  }

  SignedIn byEmail() {
    return signIn.signIn(SignInRequest.byEmail(EMAIL, PASSWORD));
  }

  SignedIn byPhone(Phone phone) {
    return signIn.signIn(SignInRequest.byPhone(phone.dialCode(), phone.number(), PASSWORD));
  }

  int count(ShardId shard, String table) {
    return stores
        .shardSql(shard)
        .sql("SELECT COUNT(*) FROM " + table + " WHERE customer_id = :id")
        .param("id", customer)
        .query(Integer.class)
        .single();
  }

  Map<String, Object> account(ShardId shard) {
    return stores
        .shardSql(shard)
        .sql("SELECT * FROM customer_account WHERE customer_id = :id")
        .param("id", customer)
        .query()
        .singleRow();
  }

  Map<String, Object> route() {
    return stores
        .directorySql()
        .sql("SELECT * FROM account_route WHERE customer_id = :id")
        .param("id", customer)
        .query()
        .singleRow();
  }

  int directoryRows(String table) {
    return stores.directorySql().sql("SELECT COUNT(*) FROM " + table).query(Integer.class).single();
  }

  List<String> numbers() {
    return stores
        .directorySql()
        .sql(
            """
            SELECT normalized_value FROM login_identifier
            WHERE customer_id = :id AND identifier_type = 'PHONE'
            """)
        .param("id", customer)
        .query(String.class)
        .list();
  }

  /** One shard has all of the account, the directory names that one, and no move is left. */
  void assertSettledIn(ShardId home) {
    assertThat(directoryRows("migration_journal")).isZero();
    assertThat(stores.directory.shardOf(customer)).contains(home);
    assertThat(account(home).get("MIGRATION_ID")).isNull();
    assertThat(TABLES)
        .allSatisfy(table -> assertThat(count(other(home), table)).as(table).isZero());
    // Both identifiers sign in, and the new sessions work.
    assertThat(byPhone(saved().phone()).identity().customerId()).isEqualTo(customer);
    var session = sessions.refresh(byEmail().refreshToken().value());
    assertThat(sessions.authenticate(session.accessToken().value())).isEqualTo(customer);
  }

  static void assertUnavailable(Runnable call) {
    var failure = catchThrowable(call::run);
    switch (failure) {
      case ProfileFailure profile ->
          assertThat(profile.kind()).isEqualTo(ProfileFailure.Kind.UNAVAILABLE);
      case SignInFailure signIn ->
          assertThat(signIn.kind()).isEqualTo(SignInFailure.Kind.UNAVAILABLE);
      case SessionFailure session ->
          assertThat(session.kind()).isEqualTo(SessionFailure.Kind.UNAVAILABLE);
      case null, default -> throw new AssertionError("Expected an outage", failure);
    }
  }

  void assertSignedOut(SignedIn session) {
    assertThatThrownBy(() -> sessions.refresh(session.refreshToken().value()))
        .isInstanceOfSatisfying(
            SessionFailure.class,
            failure -> assertThat(failure.kind()).isEqualTo(SessionFailure.Kind.UNAUTHENTICATED));
  }

  private static String logged(Runnable work) {
    var output = new ByteArrayOutputStream();
    var logger = Logger.getLogger(AccountMoveService.class.getName());
    var handler = new StreamHandler(output, new SimpleFormatter());
    logger.addHandler(handler);
    try {
      work.run();
    } finally {
      logger.removeHandler(handler);
      handler.close();
    }
    return output.toString(StandardCharsets.UTF_8);
  }

  @Test
  void aCountryOnTheOtherShardMovesTheWholeAccount() {
    var before = account(ShardId.A);

    var edited = profiles.edit(customer, new Edit(null, "KR", "1991-02-03", false, null));

    var expected = new Details(OLD, "KR", LocalDate.of(1991, 2, 3), PASSPORT);
    assertThat(edited.details()).isEqualTo(expected);
    assertThat(saved()).isEqualTo(expected);
    var after = account(ShardId.B);
    assertThat(after.get("VERSION")).isEqualTo((int) before.get("VERSION") + 1);
    for (String column : List.of("VERSION", "COUNTRY_OF_RESIDENCE", "BIRTHDAY")) {
      before.remove(column);
      after.remove(column);
    }
    assertThat(after).usingRecursiveComparison().isEqualTo(before);
    assertThat(route().get("ROUTING_VERSION")).isEqualTo(2);
    assertThat(route().get("MOVED_AT")).isNotNull();
    assertSettledIn(ShardId.B);
  }

  @Test
  void theAccountCanMoveBackAgain() {
    var session = byEmail();
    profiles.edit(customer, to("KR"));

    profiles.edit(customer, to("JP"));

    assertThat(saved()).isEqualTo(new Details(OLD, "JP", LocalDate.of(1990, 1, 1), PASSPORT));
    assertThat(route().get("ROUTING_VERSION")).isEqualTo(3);
    sessions.refresh(session.refreshToken().value());
    assertSettledIn(ShardId.A);
  }

  /** Only a new country moves an account. A changed shard rule never moves one by surprise. */
  @Test
  void anEditWithoutANewCountryStaysInItsShard() {
    stores
        .shardSql(ShardId.A)
        .sql("UPDATE customer_account SET country_of_residence = 'KR'")
        .update();

    profiles.edit(customer, new Edit(null, "KR", "1991-02-03", false, null));

    assertThat(saved().birthday()).isEqualTo(LocalDate.of(1991, 2, 3));
    assertThat(route().get("ROUTING_VERSION")).isEqualTo(1);
    assertSettledIn(ShardId.A);
  }

  @Test
  void aNewNumberAndANewCountryAreSavedTogether() {
    profiles.edit(customer, new Edit(NEW, "KR", null, true, null));

    assertThat(saved()).isEqualTo(new Details(NEW, "KR", LocalDate.of(1990, 1, 1), null));
    assertSettledIn(ShardId.B);
    assertThat(numbers()).containsExactly(NEW.key());
    assertThat(directoryRows("phone_change")).isZero();
    // The old number is free in the directory and in the shard that the account has left.
    UUID next = register("next@example.com", OLD, "JP");
    assertThat(byPhone(OLD).identity().customerId()).isEqualTo(next);
  }

  @Test
  void aNumberOfAnotherAccountStopsTheEditBeforeAnythingMoves() {
    register("b@example.com", NEW, "KR");

    assertThatThrownBy(() -> profiles.edit(customer, new Edit(NEW, "KR", null, false, null)))
        .isInstanceOfSatisfying(
            ProfileFailure.class,
            failure -> assertThat(failure.kind()).isEqualTo(ProfileFailure.Kind.PHONE_TAKEN));

    assertThat(route().get("ROUTING_VERSION")).isEqualTo(1);
    assertSettledIn(ShardId.A);
  }

  @Test
  void theCustomerStaysSignedInOnEveryDevice() {
    var phone = byPhone(OLD);
    var laptop = byEmail();
    var rotated = sessions.refresh(laptop.refreshToken().value());
    // Later the used token is no longer a harmless repeat.
    clock.advance(Duration.ofSeconds(11));

    profiles.edit(customer, to("KR"));

    assertThat(sessions.authenticate(rotated.accessToken().value())).isEqualTo(customer);
    var next = sessions.refresh(rotated.refreshToken().value());
    // A token that was used before the move is still recognised, and ends that session.
    assertSignedOut(laptop);
    assertSignedOut(next);
    sessions.signOut(sessions.refresh(phone.refreshToken().value()).accessToken().value());
    assertSignedOut(phone);
    assertSettledIn(ShardId.B);
  }

  @Test
  void afterTheMoveOnlyTheNewShardIsAsked() {
    byEmail();
    byPhone(OLD);
    // A slow cache comes after the customer can go on in the new shard.
    hooks.put(new At(false, Step.OPEN), () -> assertThat(routes.entries).hasSize(2));
    profiles.edit(customer, to("KR"));
    asked.clear();

    // The move has removed both routes, so each sign-in starts with a cache miss.
    assertThat(routes.entries).isEmpty();
    var session = byEmail();
    byPhone(OLD);
    sessions.signOut(sessions.refresh(session.refreshToken().value()).accessToken().value());
    profiles.edit(customer, birthday("1991-02-03"));

    assertThat(asked).containsExactly(ShardId.B);
    assertThat(routes.entries).hasSize(2).containsValue(new Route(customer, ShardId.B));
    assertThat(routes.entries).doesNotContainValue(new Route(customer, ShardId.A));
  }

  @Test
  void aRouteThatStayedInTheCacheIsCorrectedBySignIn() {
    byEmail();
    byPhone(OLD);
    routes.down = true;

    String log = logged(() -> profiles.edit(customer, to("KR")));

    routes.down = false;
    assertThat(log)
        .contains("Cached routes of a moved account were not removed: IllegalStateException");
    assertThat(routes.entries).hasSize(2).doesNotContainValue(new Route(customer, ShardId.B));
    assertSettledIn(ShardId.B);
    assertThat(routes.entries).hasSize(2).doesNotContainValue(new Route(customer, ShardId.A));
  }

  /** What a stopped move leaves for recovery. */
  enum Left {
    NOTHING,
    /** The customer can go on. Only the journal and one of the two accounts have to go. */
    CLEAN_UP,
    /** The account takes no changes until recovery has run. */
    FROZEN_ACCOUNT
  }

  /**
   * A move that stopped at some step.
   *
   * @param answered whether the customer still got the saved profile
   * @param home where the account is in the end
   */
  record Stop(List<At> failing, boolean answered, Left left, ShardId home) {}

  static Stream<Stop> stops() {
    var copied = new At(false, Step.COPY);
    return Stream.of(
        // Before the switch nothing has happened for the customer, and the request undoes the rest.
        new Stop(List.of(new At(true, Step.START)), false, Left.NOTHING, ShardId.A),
        new Stop(List.of(new At(false, Step.START)), false, Left.NOTHING, ShardId.A),
        new Stop(List.of(new At(true, Step.FREEZE)), false, Left.NOTHING, ShardId.A),
        new Stop(List.of(new At(false, Step.FREEZE)), false, Left.NOTHING, ShardId.A),
        new Stop(List.of(new At(true, Step.COPY)), false, Left.NOTHING, ShardId.A),
        new Stop(List.of(copied), false, Left.NOTHING, ShardId.A),
        new Stop(List.of(new At(true, Step.SWITCH)), false, Left.NOTHING, ShardId.A),
        // The switch was done and only its answer is missing: the journal knows.
        new Stop(List.of(new At(false, Step.SWITCH)), true, Left.NOTHING, ShardId.B),
        // The new account counts, but it stays frozen until somebody opens it.
        new Stop(List.of(new At(true, Step.DECIDE)), false, Left.FROZEN_ACCOUNT, ShardId.B),
        new Stop(List.of(new At(false, Step.DECIDE)), false, Left.FROZEN_ACCOUNT, ShardId.B),
        new Stop(List.of(new At(true, Step.OPEN)), true, Left.FROZEN_ACCOUNT, ShardId.B),
        // From then on only the old account is left to remove.
        new Stop(List.of(new At(false, Step.OPEN)), true, Left.CLEAN_UP, ShardId.B),
        new Stop(List.of(new At(true, Step.REMOVE)), true, Left.CLEAN_UP, ShardId.B),
        new Stop(List.of(new At(false, Step.REMOVE)), true, Left.CLEAN_UP, ShardId.B),
        new Stop(List.of(new At(true, Step.END)), true, Left.CLEAN_UP, ShardId.B),
        new Stop(List.of(new At(false, Step.END)), true, Left.NOTHING, ShardId.B),
        // Undoing can stop as well. The old shard comes first, so it alone decides who can go on.
        undoing(new At(false, Step.START), new At(true, Step.DECIDE), Left.CLEAN_UP),
        undoing(new At(false, Step.FREEZE), new At(true, Step.DECIDE), Left.FROZEN_ACCOUNT),
        undoing(copied, new At(true, Step.DECIDE), Left.FROZEN_ACCOUNT),
        undoing(copied, new At(false, Step.DECIDE), Left.FROZEN_ACCOUNT),
        undoing(copied, new At(true, Step.UNFREEZE), Left.FROZEN_ACCOUNT),
        undoing(copied, new At(false, Step.UNFREEZE), Left.CLEAN_UP),
        undoing(copied, new At(true, Step.DISCARD), Left.CLEAN_UP),
        undoing(copied, new At(false, Step.DISCARD), Left.CLEAN_UP),
        undoing(copied, new At(true, Step.END), Left.CLEAN_UP),
        undoing(copied, new At(false, Step.END), Left.NOTHING));
  }

  private static Stop undoing(At first, At second, Left left) {
    return new Stop(List.of(first, second), false, left, ShardId.A);
  }

  @ParameterizedTest
  @MethodSource("stops")
  void aMoveThatStopsAtAnyStepEndsInOneShard(Stop stop) {
    var session = byEmail();
    var edit = new Edit(NEW, "KR", null, false, null);
    var before = saved();
    var after = new Details(NEW, "KR", LocalDate.of(1990, 1, 1), PASSPORT);

    stop.failing().forEach(this::fail);
    if (stop.answered()) {
      assertThat(profiles.edit(customer, edit).details()).isEqualTo(after);
    } else {
      assertUnavailable(() -> profiles.edit(customer, edit));
    }
    hooks.clear();

    // Until recovery has run, the directory already names one complete account.
    boolean switched = stores.directory.shardOf(customer).equals(Optional.of(ShardId.B));
    assertThat(switched).isEqualTo(stop.home() == ShardId.B);
    assertThat(saved()).isEqualTo(switched ? after : before);
    // Sign-in works, or it asks to try again. It never says that the password is wrong.
    if (stop.left() == Left.FROZEN_ACCOUNT) {
      assertUnavailable(this::byEmail);
    } else {
      assertThat(byEmail().identity().customerId()).isEqualTo(customer);
    }

    int open = stop.left() == Left.NOTHING ? 0 : 1;
    assertThat(directoryRows("migration_journal")).isEqualTo(open);
    clock.advance(SETTLE_AFTER.minusSeconds(1));
    assertThat(moves.settleUnfinished(50)).isZero();
    clock.advance(Duration.ofSeconds(1));
    assertThat(moves.settleUnfinished(50)).isEqualTo(open);
    clock.advance(SETTLE_PHONE_AFTER);
    profiles.settleUnfinished(50);

    assertThat(saved()).isEqualTo(switched ? after : before);
    assertSettledIn(stop.home());
    assertThat(numbers()).containsExactly(saved().phone().key());
    assertThat(directoryRows("phone_change")).isZero();
    var refreshed = sessions.refresh(session.refreshToken().value());

    // The same edit can be sent again, whether or not it was saved.
    assertThat(profiles.edit(customer, edit).details()).isEqualTo(after);
    assertSettledIn(ShardId.B);
    assertThat(numbers()).containsExactly(NEW.key());
    sessions.refresh(refreshed.refreshToken().value());
  }

  static Stream<At> places() {
    return Arrays.stream(Step.values())
        .filter(step -> step != Step.UNFREEZE && step != Step.DISCARD)
        .flatMap(step -> Stream.of(new At(true, step), new At(false, step)));
  }

  /** A request that hangs long enough is taken for dead. It must notice, and may only repeat. */
  @ParameterizedTest
  @MethodSource("places")
  void recoveryCanOvertakeARunningMoveAtAnyStep(At place) {
    var session = byEmail();
    hooks.put(
        place,
        () -> {
          hooks.clear();
          clock.advance(SETTLE_AFTER);
          moves.settleUnfinished(50);
        });

    assertThat(profiles.edit(customer, to("KR")).details().countryOfResidence()).isEqualTo("KR");

    assertThat(hooks).isEmpty();
    sessions.refresh(session.refreshToken().value());
    assertSettledIn(ShardId.B);
  }

  /** The move is decided, but the shard that the account has left did not answer any more. */
  @Test
  void anOldAccountThatIsStillThereNoLongerCounts() {
    byEmail();
    byPhone(OLD);
    routes.down = true;
    fail(new At(true, Step.REMOVE));
    profiles.edit(customer, new Edit(NEW, "KR", null, false, null));
    routes.down = false;
    hooks.clear();
    assertThat(count(ShardId.A, "customer_account")).isOne();

    // The cached routes still lead to the old account. Its number signs nobody in any more, and it
    // is not free either, because the old shard could not store it a second time.
    assertThatThrownBy(() -> byPhone(OLD))
        .isInstanceOfSatisfying(
            SignInFailure.class,
            failure -> assertThat(failure.kind()).isEqualTo(SignInFailure.Kind.REJECTED));
    assertThatThrownBy(() -> register("next@example.com", OLD, "JP"))
        .isInstanceOfSatisfying(
            RegistrationFailure.class,
            failure -> assertThat(failure.kind()).isEqualTo(RegistrationFailure.Kind.PHONE_TAKEN));
    // A password that is changed now is the one that counts.
    resets.request(EMAIL);
    registration.retryPendingMail(10);
    resets.confirm(mailed.getLast(), "Synthetic2!", "Synthetic2!");
    assertThat(signIn.signIn(SignInRequest.byEmail(EMAIL, "Synthetic2!")).identity().customerId())
        .isEqualTo(customer);

    // The number waits for the move, even if its own recovery runs first.
    clock.advance(SETTLE_PHONE_AFTER);
    var waiting = account(ShardId.B).get("VERSION");
    assertThat(profiles.settleUnfinished(50)).isZero();
    assertThat(account(ShardId.B).get("VERSION")).isEqualTo(waiting);
    assertThat(numbers()).containsExactlyInAnyOrder(OLD.key(), NEW.key());
    assertThat(moves.settleUnfinished(50)).isOne();
    assertThat(profiles.settleUnfinished(50)).isOne();
    assertThat(numbers()).containsExactly(NEW.key());
    UUID next = register("next@example.com", OLD, "JP");
    assertThat(byPhone(OLD).identity().customerId()).isEqualTo(next);
  }

  /**
   * The registration of this account was never confirmed in the directory. Anyone who registers the
   * same email address later settles that with the shard, and the new shard knows no registration.
   */
  @Test
  void anUnconfirmedRegistrationIsConfirmedBeforeTheAccountMoves() {
    stores
        .directorySql()
        .sql("INSERT INTO registration_reservation (customer_id, reserved_at) VALUES (?, ?)")
        .params(customer, START.atOffset(ZoneOffset.UTC))
        .update();

    profiles.edit(customer, to("KR"));
    clock.advance(Duration.ofHours(1));

    assertThatThrownBy(() -> register(EMAIL, NEW, "KR"))
        .isInstanceOfSatisfying(
            RegistrationFailure.class,
            failure -> assertThat(failure.kind()).isEqualTo(RegistrationFailure.Kind.EMAIL_TAKEN));
    assertSettledIn(ShardId.B);
  }

  /** Recovery has removed the copy and stopped there. The hanging request must not switch to it. */
  @Test
  void aMoveThatIsBeingUndoneCannotSwitchAnyMore() {
    hooks.put(
        new At(true, Step.SWITCH),
        () -> {
          hooks.clear();
          fail(new At(true, Step.END));
          clock.advance(SETTLE_AFTER);
          assertThat(moves.settleUnfinished(50)).isZero();
          hooks.clear();
          assertThat(count(ShardId.B, "customer_account")).isZero();
          assertThat(directoryRows("migration_journal")).isOne();
        });

    // The request ends what recovery has begun, and starts again.
    assertThat(profiles.edit(customer, to("KR")).details().countryOfResidence()).isEqualTo("KR");

    assertThat(route().get("ROUTING_VERSION")).isEqualTo(2);
    assertSettledIn(ShardId.B);
  }

  @Test
  void aSlowCleanUpCannotRemoveWhatANewerMoveHasBrought() {
    // The first move is undone, and the second one brings the account to the same shard.
    fail(new At(false, Step.COPY));
    overtakeAt(new At(true, Step.DISCARD), "KR");
    assertUnavailable(() -> profiles.edit(customer, to("KR")));
    assertSettledIn(ShardId.B);

    // Now a move that is done, and one that brings the account back to the shard it has left.
    overtakeAt(new At(true, Step.REMOVE), "KR");
    profiles.edit(customer, to("JP"));
    assertThat(saved().countryOfResidence()).isEqualTo("KR");
    assertSettledIn(ShardId.B);
  }

  @Test
  void aSlowCleanUpCannotOpenWhatANewerMoveHasFrozen() {
    var newer = new Move(UUID.randomUUID(), customer, ShardId.B, ShardId.A);
    hooks.put(
        new At(true, Step.OPEN),
        () -> {
          hooks.clear();
          clock.advance(SETTLE_AFTER);
          assertThat(moves.settleUnfinished(50)).isOne();
          int version = (int) account(ShardId.B).get("VERSION");
          assertThat(stores.moveJournal.start(newer, clock.instant())).isTrue();
          assertThat(stores.movable.get(ShardId.B).freeze(newer, version)).isPresent();
        });

    profiles.edit(customer, to("KR"));

    assertThat(account(ShardId.B).get("MIGRATION_ID")).isEqualTo(newer.id());
    clock.advance(SETTLE_AFTER);
    assertThat(moves.settleUnfinished(50)).isOne();
    assertSettledIn(ShardId.B);
  }

  /** Recovery ends the running move there, and the customer moves again before it goes on. */
  void overtakeAt(At place, String country) {
    hooks.put(
        place,
        () -> {
          hooks.clear();
          clock.advance(SETTLE_AFTER);
          assertThat(moves.settleUnfinished(50)).isOne();
          profiles.edit(customer, to(country));
        });
  }

  @Test
  void requestsThatMeetAMoveWaitForItAndGoOnInTheNewShard() throws Exception {
    var laptop = byEmail();
    var phone = byPhone(OLD);
    try (var pool = Executors.newFixedThreadPool(5)) {
      List<Future<?>> requests = new ArrayList<>();
      hooks.put(
          new At(true, Step.COPY),
          () -> {
            hooks.clear();
            routeReads.clear();
            requests.add(pool.submit(() -> byPhone(OLD)));
            requests.add(pool.submit(() -> sessions.refresh(laptop.refreshToken().value())));
            requests.add(pool.submit(() -> sessions.signOut(phone.accessToken().value())));
            requests.add(pool.submit(() -> profiles.edit(customer, birthday("1991-02-03"))));
            // A second click on the same country.
            requests.add(pool.submit(() -> profiles.edit(customer, to("KR"))));
            // Each of them was refused at least twice when the move goes on.
            await()
                .pollInterval(Duration.ofMillis(10))
                .until(
                    () ->
                        routeReads.size() == 5
                            && routeReads.values().stream().allMatch(reads -> reads >= 3));
          });

      profiles.edit(customer, to("KR"));

      var signedIn = (SignedIn) requests.get(0).get(30, TimeUnit.SECONDS);
      var refreshed = (SignedIn) requests.get(1).get(30, TimeUnit.SECONDS);
      requests.get(2).get(30, TimeUnit.SECONDS);
      requests.get(3).get(30, TimeUnit.SECONDS);
      requests.get(4).get(30, TimeUnit.SECONDS);
      assertThat(signedIn.identity().customerId()).isEqualTo(customer);
      sessions.refresh(signedIn.refreshToken().value());
      sessions.refresh(refreshed.refreshToken().value());
      assertSignedOut(phone);
    }
    assertThat(saved()).isEqualTo(new Details(OLD, "KR", LocalDate.of(1991, 2, 3), PASSPORT));
    assertThat(route().get("ROUTING_VERSION")).isEqualTo(2);
    assertSettledIn(ShardId.B);
  }

  /** The account is gone from the shard that the directory has just named. */
  @Test
  void aRequestFollowsAnAccountThatLeavesAfterItsRouteWasRead() {
    Consumer<String> leaveTo =
        country -> afterRouteRead.set(() -> profiles.edit(customer, to(country)));

    leaveTo.accept("KR");
    assertThat(saved().countryOfResidence()).isEqualTo("KR");
    leaveTo.accept("JP");
    var session = byEmail();
    leaveTo.accept("KR");
    session = sessions.refresh(session.refreshToken().value());
    leaveTo.accept("JP");
    profiles.edit(customer, birthday("1991-02-03"));
    leaveTo.accept("KR");
    sessions.signOut(session.accessToken().value());

    assertThat(afterRouteRead.get()).isNull();
    assertSignedOut(session);
    assertThat(saved().birthday()).isEqualTo(LocalDate.of(1991, 2, 3));
    assertSettledIn(ShardId.B);
  }

  /** A request that runs beside the test. */
  record Request<T>(FutureTask<T> task, Thread thread) {
    static <T> Request<T> start(Callable<T> call) {
      var task = new FutureTask<>(call);
      return new Request<>(task, Thread.ofPlatform().daemon().start(task));
    }

    T answer() throws Exception {
      return task.get(30, TimeUnit.SECONDS);
    }
  }

  /** Starts a request that has read where the account is, and stops there until it may go on. */
  private <T> Request<T> stoppedAfterItsRoute(AtomicBoolean goOn, Callable<T> call) {
    afterRouteRead.set(() -> await().untilTrue(goOn));
    var request = Request.start(call);
    await().until(() -> afterRouteRead.get() == null);
    return request;
  }

  /** Waits until each request has an answer, or was refused and is waiting for the move now. */
  private void awaitRefused(Request<?>... requests) {
    await()
        .pollInterval(Duration.ofMillis(10))
        .until(
            () ->
                Stream.of(requests)
                    .allMatch(
                        request ->
                            request.task().isDone()
                                || routeReads.getOrDefault(request.thread(), 0) >= 2));
  }

  static ShardId other(ShardId shard) {
    return shard == ShardId.A ? ShardId.B : ShardId.A;
  }

  static String countryOf(ShardId shard) {
    return shard == ShardId.A ? "JP" : "KR";
  }

  void moveTo(ShardId shard) {
    profiles.edit(customer, to(countryOf(shard)));
    assertThat(stores.directory.shardOf(customer)).contains(shard);
  }

  /**
   * Moves the account while something else happens in the middle: the new shard has its copy, and
   * the directory still names the old one. Then the route is switched, or the move is undone.
   */
  private void moveTo(ShardId shard, boolean switched, Runnable beforeTheSwitch) {
    hooks.put(
        new At(true, Step.SWITCH),
        () -> {
          hooks.clear();
          routeReads.clear();
          assertThat(count(shard, "customer_account")).isOne();
          beforeTheSwitch.run();
          if (!switched) {
            throw new IllegalStateException("synthetic failure");
          }
        });
    Runnable edit =
        () -> profiles.edit(customer, new Edit(null, countryOf(shard), "1991-02-03", false, null));
    if (switched) {
      edit.run();
    } else {
      assertUnavailable(edit);
    }
    assertThat(hooks).isEmpty();
  }

  static Stream<Arguments> returns() {
    return Arrays.stream(ShardId.values())
        .flatMap(home -> Stream.of(Arguments.of(home, true), Arguments.of(home, false)));
  }

  /**
   * A cached route can outlive its move, because the cache was down or a slow sign-in stored it
   * late. When the account comes back, that route leads to a copy that does not count yet.
   */
  @ParameterizedTest
  @MethodSource("returns")
  void aStaleRouteOpensNoSessionInACopyBeforeTheSwitch(ShardId home, boolean switched)
      throws Exception {
    moveTo(home);
    byEmail();
    byPhone(OLD);
    var stale = Map.copyOf(routes.entries);
    moveTo(other(home));
    routes.entries.putAll(stale);
    assertThat(routes.entries).hasSize(2).doesNotContainValue(new Route(customer, other(home)));
    int devices = count(other(home), "refresh_session");
    List<Request<SignedIn>> signIns = new ArrayList<>();

    moveTo(
        home,
        switched,
        () -> {
          signIns.add(Request.start(this::byEmail));
          signIns.add(Request.start(() -> byPhone(OLD)));
          awaitRefused(signIns.toArray(Request[]::new));
          assertThat(count(home, "refresh_session")).isEqualTo(devices);
        });

    for (var signIn : signIns) {
      sessions.refresh(signIn.answer().refreshToken().value());
    }
    assertSettledIn(switched ? home : other(home));
    assertThat(routes.entries)
        .hasSize(2)
        .containsValue(new Route(customer, shardOf(customer).orElseThrow()));
  }

  /** The same for slow requests that have read the route before the account left. */
  @ParameterizedTest
  @MethodSource("returns")
  void aRequestWithAnOldRouteNeitherReadsNorChangesACopyBeforeTheSwitch(
      ShardId home, boolean switched) throws Exception {
    moveTo(home);
    var laptop = byEmail();
    var phone = byPhone(OLD);
    routes.entries.clear();
    var goOn = new AtomicBoolean();
    var read = stoppedAfterItsRoute(goOn, () -> profiles.read(customer));
    var mail = stoppedAfterItsRoute(goOn, Executors.callable(() -> resets.request(EMAIL)));
    var signIn = stoppedAfterItsRoute(goOn, this::byEmail);
    var refresh = stoppedAfterItsRoute(goOn, () -> sessions.refresh(laptop.refreshToken().value()));
    var signOut =
        stoppedAfterItsRoute(
            goOn, Executors.callable(() -> sessions.signOut(phone.accessToken().value())));
    var edit =
        stoppedAfterItsRoute(
            goOn, () -> profiles.edit(customer, new Edit(null, null, null, true, null)));
    moveTo(other(home));
    var before = saved();
    int devices = count(other(home), "refresh_session");

    moveTo(
        home,
        switched,
        () -> {
          goOn.set(true);
          await().until(() -> read.task().isDone() && mail.task().isDone());
          awaitRefused(signIn, refresh, signOut, edit);
          assertThat(count(home, "refresh_session")).isEqualTo(devices);
          assertThat(count(home, "one_time_token") + count(home, "outbox")).isZero();
          assertThat(account(home).get("VERSION"))
              .isEqualTo((int) account(other(home)).get("VERSION") + 1);
        });

    // What the edit brings along is not saved yet, so nobody may see it.
    assertThat(read.answer().details()).isEqualTo(before);
    mail.answer();
    sessions.refresh(signIn.answer().refreshToken().value());
    sessions.refresh(refresh.answer().refreshToken().value());
    signOut.answer();
    assertSignedOut(phone);
    edit.answer();
    ShardId last = switched ? home : other(home);
    var birthday = switched ? LocalDate.of(1991, 2, 3) : before.birthday();
    assertThat(saved()).isEqualTo(new Details(OLD, countryOf(last), birthday, null));
    assertSettledIn(last);
  }

  String resetLink() {
    resets.request(EMAIL);
    assertThat(registration.retryPendingMail(10)).isOne();
    return mailed.getLast();
  }

  void assertGone(String link) {
    assertThatThrownBy(() -> resets.confirm(link, "Synthetic2!", "Synthetic2!"))
        .isInstanceOfSatisfying(
            RegistrationFailure.class,
            failure -> assertThat(failure.kind()).isEqualTo(RegistrationFailure.Kind.TOKEN_GONE));
  }

  /** The link ends with the move, but it stays if the move is undone. The answer waits for that. */
  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void aResetLinkThatMeetsAMoveWaitsForItsEnd(boolean switched) throws Exception {
    var session = byEmail();
    String link = resetLink();
    List<Request<Object>> resetting = new ArrayList<>();

    moveTo(
        ShardId.B,
        switched,
        () -> {
          resetting.add(
              Request.start(
                  Executors.callable(() -> resets.confirm(link, "Synthetic2!", "Synthetic2!"))));
          awaitRefused(resetting.getFirst());
        });

    if (switched) {
      assertThatThrownBy(resetting.getFirst()::answer)
          .cause()
          .isInstanceOfSatisfying(
              RegistrationFailure.class,
              failure -> assertThat(failure.kind()).isEqualTo(RegistrationFailure.Kind.TOKEN_GONE));
      // Nothing else has changed: the old password and the open session still work.
      sessions.refresh(session.refreshToken().value());
      assertSettledIn(ShardId.B);
    } else {
      resetting.getFirst().answer();
      assertThat(signIn.signIn(SignInRequest.byEmail(EMAIL, "Synthetic2!")).identity().customerId())
          .isEqualTo(customer);
      assertSignedOut(session);
    }
  }

  /** While a stopped move waits for recovery, a link that still works is not called invalid. */
  @Test
  void onlyALinkThatStillWorksCanBeTriedAgainWhileTheAccountIsFrozen() {
    String used = resetLink();
    resets.confirm(used, PASSWORD, PASSWORD);
    String expired = resetLink();
    clock.advance(Duration.ofMinutes(40));
    String valid = resetLink();
    clock.advance(Duration.ofMinutes(20));
    String unknown = new ActivationTokens(new SecureRandom()).issue(ShardId.A);
    var session = byEmail();
    revoked.lifetimes.clear();
    fail(new At(false, Step.FREEZE));
    fail(new At(true, Step.DECIDE));
    assertUnavailable(() -> profiles.edit(customer, to("KR")));
    hooks.clear();
    for (int attempt = 0; attempt < 5; attempt++) {
      assertThatThrownBy(() -> signIn.signIn(SignInRequest.byEmail(EMAIL, "Wrong1234!")))
          .isInstanceOf(SignInFailure.class);
    }
    var links = stores.shardSql(ShardId.A).sql("SELECT * FROM one_time_token ORDER BY expires_at");
    var before = links.query().listOfRows();
    var frozen = account(ShardId.A);

    assertThatThrownBy(() -> resets.confirm(valid, "Synthetic2!", "Synthetic2!"))
        .isInstanceOfSatisfying(
            ConfirmFailure.class, failure -> assertThat(failure.unchanged()).isTrue());
    assertGone(used);
    assertGone(expired);
    assertGone(unknown);

    // No link was used up, no session has ended, and the lock is still there.
    assertThat(links.query().listOfRows()).isEqualTo(before);
    assertThat(account(ShardId.A)).usingRecursiveComparison().isEqualTo(frozen);
    assertThat(revoked.lifetimes).isEmpty();
    assertThatThrownBy(this::byEmail)
        .isInstanceOfSatisfying(
            SignInFailure.class,
            failure -> assertThat(failure.kind()).isEqualTo(SignInFailure.Kind.LOCKED));
    clock.advance(SETTLE_AFTER);
    assertThat(moves.settleUnfinished(50)).isOne();
    sessions.refresh(session.refreshToken().value());
    resets.confirm(valid, "Synthetic2!", "Synthetic2!");
    assertThat(signIn.signIn(SignInRequest.byEmail(EMAIL, "Synthetic2!")).identity().customerId())
        .isEqualTo(customer);
    assertGone(valid);
  }

  @Test
  void anAccountWhoseMoveStoppedCanOnlyBeReadUntilRecovery() throws Exception {
    var session = byEmail();
    fail(new At(false, Step.FREEZE));
    fail(new At(true, Step.DECIDE));
    assertUnavailable(() -> profiles.edit(customer, to("KR")));
    hooks.clear();
    int mails = mailed.size();

    assertThat(saved().countryOfResidence()).isEqualTo("JP");
    assertThat(sessions.authenticate(session.accessToken().value())).isEqualTo(customer);
    // The edit that moves it can bring a new number, so the old one must not settle a change.
    assertThatThrownBy(() -> stores.profiles.get(ShardId.A).settle(customer))
        .isInstanceOf(AccountMoving.class);
    // Each of these waits a second before it gives up.
    try (var pool = Executors.newFixedThreadPool(5)) {
      List<Runnable> changes =
          List.of(
              this::byEmail,
              () -> sessions.refresh(session.refreshToken().value()),
              () -> sessions.signOut(session.accessToken().value()),
              () -> profiles.edit(customer, birthday("1991-02-03")),
              () -> profiles.edit(customer, to("KR")));
      List<Future<?>> refused = new ArrayList<>();
      changes.forEach(change -> refused.add(pool.submit(() -> assertUnavailable(change))));
      for (Future<?> result : refused) {
        result.get(30, TimeUnit.SECONDS);
      }
    }
    resets.request(EMAIL);
    registration.retryPendingMail(10);
    assertThat(mailed).hasSize(mails);

    clock.advance(SETTLE_AFTER);
    assertThat(moves.settleUnfinished(50)).isOne();

    sessions.refresh(session.refreshToken().value());
    assertSettledIn(ShardId.A);
  }

  /** The link names the shard that issued it, and that shard no longer knows the account. */
  @Test
  void aResetLinkEndsWithTheMoveAndANewOneWorks() {
    var session = byEmail();
    String old = resetLink();
    profiles.edit(customer, to("KR"));

    assertGone(old);
    resets.confirm(resetLink(), "Synthetic2!", "Synthetic2!");

    assertThat(signIn.signIn(SignInRequest.byEmail(EMAIL, "Synthetic2!")).identity().customerId())
        .isEqualTo(customer);
    // The reset also ends a session that moved with the account.
    assertSignedOut(session);
  }

  /** The directory never lets this happen, so it stands for damage from elsewhere. */
  @Test
  void aConflictInTheNewShardLeavesTheAccountWhereItWas() {
    var session = byEmail();
    var korean = new Phone("+82", "1099999999");
    UUID other = register("b@example.com", korean, "KR");
    var shard = stores.shardSql(ShardId.B);
    shard.sql("UPDATE customer_account SET email = :email").param("email", EMAIL).update();

    assertUnavailable(() -> profiles.edit(customer, new Edit(NEW, "KR", null, false, null)));

    assertThat(saved()).isEqualTo(new Details(OLD, "JP", LocalDate.of(1990, 1, 1), PASSPORT));
    assertThat(numbers()).containsExactly(OLD.key());
    sessions.refresh(session.refreshToken().value());
    assertSettledIn(ShardId.A);
    assertThat(shard.sql("SELECT customer_id FROM customer_account").query(UUID.class).list())
        .containsExactly(other);
  }

  @Test
  void aCopyThatDiffersIsNotUsed() {
    stores
        .shardSql(ShardId.B)
        .sql("ALTER TABLE customer_account ALTER COLUMN created_at TIMESTAMP(0) WITH TIME ZONE")
        .update();

    assertUnavailable(() -> profiles.edit(customer, to("KR")));

    assertSettledIn(ShardId.A);
  }

  @Test
  void theOldAccountStaysAsLongAsTheNewOneIsMissing() {
    hooks.put(
        new At(true, Step.OPEN),
        () -> stores.shardSql(ShardId.B).sql("DELETE FROM customer_account").update());

    String log =
        logged(
            () -> {
              profiles.edit(customer, to("KR"));
              clock.advance(SETTLE_AFTER);
              assertThat(moves.settleUnfinished(50)).isZero();
            });

    assertThat(count(ShardId.A, "customer_account")).isOne();
    assertThat(directoryRows("migration_journal")).isOne();
    assertThat(log)
        .contains(
            "Account move cleanup failed: MissingAccount",
            "Account move recovery failed 1 times: MissingAccount");
  }

  @Test
  void anAccountThatArrivesRightAfterItsNewShardWasAskedCanSignIn() {
    byEmail();
    routes.entries.replaceAll((key, route) -> new Route(customer, ShardId.B));
    // The old route has just led to a shard without the account. The directory is asked next.
    beforeRouteRead.set(() -> profiles.edit(customer, to("KR")));

    byEmail();

    assertThat(count(ShardId.B, "refresh_session")).isEqualTo(2);
    assertSettledIn(ShardId.B);
  }

  /** The shard is asked while the account is away, and the directory when it is back. */
  @Test
  void aRequestFindsAnAccountThatLeftAndCameBack() {
    var laptop = byEmail();
    var phone = byEmail();
    routes.entries.clear();

    whileAwayFor(this::byEmail);
    var refreshed = whileAwayFor(() -> sessions.refresh(laptop.refreshToken().value()));
    whileAwayFor(this::saved);
    whileAwayFor(() -> profiles.edit(customer, birthday("1991-02-03")));
    whileAwayFor(Executors.callable(() -> sessions.signOut(phone.accessToken().value())));

    assertThat(saved().birthday()).isEqualTo("1991-02-03");
    sessions.refresh(refreshed.refreshToken().value());
    assertSignedOut(phone);
    assertSettledIn(ShardId.A);
  }

  private <T> T whileAwayFor(Callable<T> call) {
    int version = (int) route().get("ROUTING_VERSION");
    afterRouteRead.set(
        () -> {
          profiles.edit(customer, to("KR"));
          beforeRouteRead.set(() -> profiles.edit(customer, to("JP")));
        });
    try {
      return call.call();
    } catch (Exception ex) {
      throw new AssertionError(ex);
    } finally {
      assertThat(route().get("ROUTING_VERSION")).isEqualTo(version + 2);
    }
  }

  /** Only a change by hand can do this. Both accounts then stay frozen until a person looks. */
  @Test
  void nothingIsOpenedOrRemovedIfTheDirectoryNamesTheOldShard() {
    hooks.put(
        new At(false, Step.SWITCH),
        () -> stores.directorySql().sql("UPDATE account_route SET shard_id = 'A'").update());

    String log =
        logged(
            () -> {
              profiles.edit(customer, to("KR"));
              clock.advance(SETTLE_AFTER);
              assertThat(moves.settleUnfinished(50)).isZero();
            });

    for (ShardId shard : ShardId.values()) {
      assertThat(account(shard).get("MIGRATION_ID")).as("in " + shard).isNotNull();
    }
    assertThat(directoryRows("migration_journal")).isOne();
    assertThat(log).contains("Account move recovery failed 1 times: MissingAccount");
  }

  @Test
  void oneMoveThatCannotBeEndedDoesNotHoldUpTheOthers() {
    UUID other = register("b@example.com", new Phone("+81", "311111111"), "JP");
    fail(new At(true, Step.DECIDE));
    assertUnavailable(() -> profiles.edit(customer, to("KR")));
    clock.advance(Duration.ofSeconds(1));
    assertUnavailable(() -> profiles.edit(other, to("KR")));
    hooks.clear();
    stores
        .shardSql(ShardId.B)
        .sql("DELETE FROM customer_account WHERE customer_id = :id")
        .param("id", customer)
        .update();
    clock.advance(SETTLE_AFTER);

    // A pass takes one move here. The first one is older, and the next pass goes on behind it.
    assertThat(moves.settleUnfinished(1)).isZero();
    assertThat(stores.has(ShardId.A, other)).isTrue();
    assertThat(moves.settleUnfinished(1)).isOne();

    assertThat(stores.has(ShardId.A, other)).isFalse();
    assertThat(stores.moveJournal.unfinished(clock.instant(), null, 50))
        .extracting(open -> open.move().customerId())
        .containsExactly(customer);
    // Then it is the first one's turn again.
    assertThat(logged(() -> assertThat(moves.settleUnfinished(1)).isZero()))
        .contains("MissingAccount");
  }

  /** Every pass takes as many as it may, the oldest first, and none of them twice. */
  @Test
  void recoveryGoesThroughTheOpenMovesInTheOrderOfTheirStart() {
    var journal = stores.moveJournal;
    List<OpenMove> started = new ArrayList<>();
    for (int i = 0; i < 5; i++) {
      UUID id =
          i == 0 ? customer : register(i + "@example.com", new Phone("+81", "31111111" + i), "JP");
      // Two of them started in the same moment.
      Instant at = START.plusSeconds(i == 3 ? 2 : i);
      var move = new Move(UUID.randomUUID(), id, ShardId.A, ShardId.B);
      assertThat(journal.start(move, at)).isTrue();
      started.add(new OpenMove(move, at));
    }
    Instant all = START.plusSeconds(4);

    var open = journal.unfinished(all, null, 50);

    assertThat(open).containsExactlyInAnyOrderElementsOf(started);
    assertThat(open).isSortedAccordingTo(Comparator.comparing(OpenMove::startedAt));
    assertThat(journal.unfinished(START.plusSeconds(3), null, 50)).isEqualTo(open.subList(0, 4));
    assertThat(journal.unfinished(all, null, 2)).isEqualTo(open.subList(0, 2));
    for (int place = 0; place < 5; place++) {
      List<OpenMove> next = new ArrayList<>(open.subList(place + 1, 5));
      next.addAll(open.subList(0, place + 1));
      assertThat(journal.unfinished(all, open.get(place), 50)).isEqualTo(next);
      assertThat(journal.unfinished(all, open.get(place), 3)).isEqualTo(next.subList(0, 3));
    }
  }

  /** While a database is down, every move waits for a timeout, and phone changes wait behind it. */
  @Test
  void recoveryStartsNoFurtherMoveAfterTwentySeconds() {
    UUID other = register("b@example.com", new Phone("+81", "311111111"), "JP");
    fail(new At(true, Step.DECIDE));
    assertUnavailable(() -> profiles.edit(customer, to("KR")));
    assertUnavailable(() -> profiles.edit(other, to("KR")));
    clock.advance(SETTLE_AFTER);
    hooks.put(new At(true, Step.DECIDE), () -> clock.advance(Duration.ofSeconds(21)));

    assertThat(moves.settleUnfinished(50)).isOne();
    assertThat(moves.settleUnfinished(50)).isOne();
    assertThat(directoryRows("migration_journal")).isZero();
  }

  @Test
  void whatFailsIsLoggedWithoutCustomerData() {
    byEmail();
    routes.down = true;
    fail(new At(true, Step.REMOVE));

    String log =
        logged(
            () -> {
              profiles.edit(customer, new Edit(NEW, "KR", null, false, null));
              clock.advance(SETTLE_AFTER);
              assertThat(moves.settleUnfinished(50)).isZero();
            });

    assertThat(log)
        .contains(
            "Account move cleanup failed: IllegalStateException",
            "Account move recovery failed 1 times: IllegalStateException")
        .doesNotContain(
            EMAIL,
            OLD.number(),
            NEW.number(),
            PASSPORT,
            customer.toString(),
            "synthetic failure",
            "IllegalArgumentException");
  }

  @Test
  void valuesOfAnAccountNeverShowUpInText() {
    var stored = stores.profiles.get(ShardId.A).find(customer).orElseThrow();
    var move = new Move(UUID.randomUUID(), customer, ShardId.A, ShardId.B);

    var copy = stores.movable.get(ShardId.A).freeze(move, stored.version()).orElseThrow();

    assertThat(copy.tables().get("customer_account")).hasSize(1);
    assertThat(copy.toString()).doesNotContain(EMAIL, OLD.number());
    assertThat(stores.moveJournal.loginKeys(customer))
        .hasSize(2)
        .allSatisfy(key -> assertThat(key.toString()).doesNotContain(EMAIL, OLD.number()));
  }
}
