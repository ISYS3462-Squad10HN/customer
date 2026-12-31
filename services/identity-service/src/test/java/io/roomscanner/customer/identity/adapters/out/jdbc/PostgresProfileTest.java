package io.roomscanner.customer.identity.adapters.out.jdbc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import io.roomscanner.customer.identity.adapters.out.crypto.AesGcmSecretSealer;
import io.roomscanner.customer.identity.adapters.out.token.JweAccessTokens;
import io.roomscanner.customer.identity.application.AccountMovePorts.Move;
import io.roomscanner.customer.identity.application.AccountMovePorts.MoveJournal;
import io.roomscanner.customer.identity.application.AccountMovePorts.Phase;
import io.roomscanner.customer.identity.application.AccountMoveService;
import io.roomscanner.customer.identity.application.AccountMoving;
import io.roomscanner.customer.identity.application.ActivationTokens;
import io.roomscanner.customer.identity.application.CustomerProfileService;
import io.roomscanner.customer.identity.application.LocalRegistrationService;
import io.roomscanner.customer.identity.application.LocalSignInService;
import io.roomscanner.customer.identity.application.LocalSignInService.SignInRequest;
import io.roomscanner.customer.identity.application.LocalSignInService.SignedIn;
import io.roomscanner.customer.identity.application.ProfileFailure;
import io.roomscanner.customer.identity.application.ProfilePorts.AccountMoves;
import io.roomscanner.customer.identity.application.ProfilePorts.OpenChange;
import io.roomscanner.customer.identity.application.ProfilePorts.PhoneClaims;
import io.roomscanner.customer.identity.application.ProfilePorts.Profile;
import io.roomscanner.customer.identity.application.RegistrationFailure;
import io.roomscanner.customer.identity.application.RegistrationPorts.ActivationToken;
import io.roomscanner.customer.identity.application.RegistrationPorts.Identifier;
import io.roomscanner.customer.identity.application.RegistrationPorts.OutboxMail;
import io.roomscanner.customer.identity.application.SessionFailure;
import io.roomscanner.customer.identity.application.SessionPorts.RevokedIds;
import io.roomscanner.customer.identity.application.SessionService;
import io.roomscanner.customer.identity.application.SignInFailure;
import io.roomscanner.customer.identity.application.SignInPorts.LoginAttempts;
import io.roomscanner.customer.identity.application.SignInPorts.Route;
import io.roomscanner.customer.identity.application.SignInPorts.RouteCache;
import io.roomscanner.customer.identity.application.SignInPorts.SessionIdentity;
import io.roomscanner.customer.identity.domain.ProfilePolicy.Edit;
import io.roomscanner.customer.identity.domain.ProfilePolicy.Phone;
import io.roomscanner.customer.identity.domain.RegistrationForm;
import io.roomscanner.customer.identity.domain.ShardId;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Profile edits (#102) and account moves (#97) that meet each other on real PostgreSQL. Whatever
 * wins, one shard has the account, and the number saved there is the only one the directory keeps
 * for it. It uses the same disposable database as {@link PostgresRegistrationTest} and is skipped
 * without it. Synthetic data.
 */
@EnabledIfEnvironmentVariable(named = "IDENTITY_TEST_JDBC_URL", matches = ".+")
class PostgresProfileTest {
  private static final String URL = System.getenv("IDENTITY_TEST_JDBC_URL");
  private static final String USER = System.getenv("IDENTITY_TEST_JDBC_USER");
  private static final String PASSWORD = System.getenv("IDENTITY_TEST_JDBC_PASSWORD");
  private static final Instant NOW = Instant.parse("2026-12-25T03:00:00Z");

  private final List<String> schemas = new ArrayList<>();
  // A small connection pool per schema, as in the service.
  private final List<HikariDataSource> pools = new ArrayList<>();
  private String suffix;
  private H2Stores stores;
  private ExecutorService pool;
  private CustomerProfileService profiles;
  // To this one every open phone change looks abandoned, even one that is still running.
  private CustomerProfileService recovery;

  @BeforeEach
  void setUp() {
    suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 12);
    stores =
        H2Stores.using(
            schema("pdir_" + suffix),
            Map.of(ShardId.A, schema("pa_" + suffix), ShardId.B, schema("pb_" + suffix)));
    pool = Executors.newFixedThreadPool(24);
    profiles = service(stores.phoneClaims, NOW);
    recovery = service(stores.phoneClaims, NOW.plus(Duration.ofHours(1)));
  }

  @AfterEach
  void tearDown() {
    pool.shutdownNow();
    pools.forEach(HikariDataSource::close);
    var admin = JdbcClient.create(new DriverManagerDataSource(URL, USER, PASSWORD));
    schemas.forEach(schema -> admin.sql("DROP SCHEMA IF EXISTS " + schema + " CASCADE").update());
  }

  @Test
  void directoryV2PreservesExistingRoutesAndReservationsAndSupportsPhoneRecovery() {
    // The usual fixture has already applied every migration. Start a directory with V1 alone.
    var source = schema("upgrade_" + UUID.randomUUID().toString().replace("-", ""));
    new ResourceDatabasePopulator(new ClassPathResource("db/directory/V1__account_directory.sql"))
        .execute(source);
    var sql = JdbcClient.create(source);
    var transactions = new TransactionTemplate(new DataSourceTransactionManager(source));
    var directory = new JdbcAccountDirectory(sql, transactions);
    UUID existing = UUID.randomUUID();
    UUID pending = UUID.randomUUID();
    assertThat(directory.reserve(existing, ShardId.A, "first@example.com", "+84100", NOW))
        .isEmpty();
    directory.commit(existing);
    assertThat(
            directory.reserve(
                pending,
                ShardId.B,
                Map.of(
                    Identifier.EMAIL, "second@example.com",
                    Identifier.PHONE, "+84200",
                    Identifier.SSO, "synthetic-subject"),
                NOW))
        .isEmpty();
    assertThat(sql.sql("SELECT to_regclass('phone_change') IS NULL").query(Boolean.class).single())
        .isTrue();
    var routes = sql.sql("SELECT * FROM account_route ORDER BY customer_id");
    var identifiers =
        sql.sql("SELECT * FROM login_identifier ORDER BY identifier_type, normalized_value");
    var reservations = sql.sql("SELECT * FROM registration_reservation");
    var originalRoutes = routes.query().listOfRows();
    var originalIdentifiers = identifiers.query().listOfRows();
    var originalReservations = reservations.query().listOfRows();

    new ResourceDatabasePopulator(new ClassPathResource("db/directory/V2__phone_change.sql"))
        .execute(source);

    assertThat(routes.query().listOfRows()).hasSize(2).isEqualTo(originalRoutes);
    assertThat(identifiers.query().listOfRows()).hasSize(5).isEqualTo(originalIdentifiers);
    assertThat(reservations.query().listOfRows()).hasSize(1).isEqualTo(originalReservations);
    assertThat(sql.sql("SELECT COUNT(*) FROM phone_change").query(Integer.class).single()).isZero();
    assertThat(
            sql.sql("SELECT to_regclass('phone_change_started') IS NOT NULL")
                .query(Boolean.class)
                .single())
        .isTrue();

    // A V1 reservation still owns its number. Releasing it makes the number available to V2. Since
    // #97 a phone change also looks for an open move, so this version needs V3 as well.
    apply(source, H2Stores.DIRECTORY_MIGRATIONS.subList(2, 3));
    var claims = new JdbcPhoneClaims(sql, transactions);
    UUID change = UUID.randomUUID();
    assertThat(claims.claim(existing, "+84200", change, NOW)).isFalse();
    assertThat(directory.release(pending)).isTrue();
    assertThat(claims.claim(existing, "+84200", change, NOW)).isTrue();
    assertThat(claims.unfinished(ShardId.A, NOW, null, 50))
        .containsExactly(new OpenChange(existing, change, NOW));
    claims.finish(existing, change, "+84100");
    assertThat(claims.unfinished(ShardId.A, NOW, null, 50)).isEmpty();
    assertThat(directory.find(Identifier.PHONE, "+84100")).contains(new Route(existing, ShardId.A));
    assertThat(directory.find(Identifier.PHONE, "+84200")).isEmpty();
  }

  @Test
  void oneNumberGoesToOneAccountAcrossBothShards() throws Exception {
    List<UUID> customers = new ArrayList<>();
    for (int i = 0; i < 8; i++) {
      customers.add(register(100 + i, i % 2 == 0 ? "JP" : "KR"));
    }
    List<Callable<Object>> tasks = new ArrayList<>();
    for (UUID customer : customers) {
      tasks.add(() -> profiles.edit(customer, phone(900)));
    }
    // A registration wants the same number at the same time.
    tasks.add(() -> register(900, "KR"));

    List<Object> results = run(tasks);

    assertThat(results.stream().filter(r -> r instanceof Profile || r instanceof UUID)).hasSize(1);
    assertThat(
            results.stream()
                .filter(
                    r ->
                        r instanceof RegistrationFailure
                            || r instanceof ProfileFailure failure
                                && failure.kind() == ProfileFailure.Kind.PHONE_TAKEN))
        .hasSize(8);
    customers.forEach(this::assertSettled);
  }

  @Test
  void editsOfDifferentFieldsAtTheSameMomentAreAllSaved() throws Exception {
    for (int round = 0; round < 10; round++) {
      UUID customer = register(200 + round, "JP");
      Edit newPhone = phone(300 + round);

      List<Object> results =
          run(
              List.of(
                  () -> profiles.edit(customer, newPhone),
                  () -> profiles.edit(customer, new Edit(null, null, "1991-02-03", false, null)),
                  () -> profiles.edit(customer, new Edit(null, null, null, true, "P1234567"))));

      assertThat(results).allMatch(Profile.class::isInstance);
      var saved = profiles.read(customer).details();
      assertThat(saved.phone()).isEqualTo(newPhone.phone());
      assertThat(saved.birthday()).isEqualTo(LocalDate.of(1991, 2, 3));
      assertThat(saved.passportNumber()).isEqualTo("P1234567");
      assertSettled(customer);
    }
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void newNumbersForOneAccountTakeTurns(boolean recovering) throws Exception {
    for (int round = 0; round < 10; round++) {
      UUID customer = register(400 + round, "JP");
      Phone before = profiles.read(customer).details().phone();
      List<Callable<Object>> tasks = new ArrayList<>();
      for (int i = 0; i < 6; i++) {
        Edit edit = phone(1000 + round * 10 + i);
        tasks.add(() -> profiles.edit(customer, edit));
        if (recovering) {
          tasks.add(() -> recovery.settleUnfinished(50));
        }
      }

      List<Object> results = run(tasks);

      assertThat(results)
          .allMatch(
              r ->
                  r instanceof Profile
                      || r instanceof Integer
                      || r instanceof ProfileFailure failure
                          && failure.kind() == ProfileFailure.Kind.UNAVAILABLE);
      List<Phone> answered = new ArrayList<>();
      for (Object result : results) {
        if (result instanceof Profile profile) {
          answered.add(profile.details().phone());
        }
      }
      Phone saved = profiles.read(customer).details().phone();
      if (answered.isEmpty()) {
        assertThat(saved).isEqualTo(before);
      } else {
        assertThat(answered).contains(saved);
      }
      assertSettled(customer);
    }
  }

  /** Without turns the claim would count on the old number while the clean-up removes it. */
  @Test
  void goingBackToTheOldNumberWaitsForTheCleanUpThatRemovesIt() throws Exception {
    UUID customer = register(600, "JP");
    UUID first = UUID.randomUUID();
    var claims = stores.phoneClaims;
    assertThat(claims.claim(customer, "+84601", first, NOW)).isTrue();
    var source = stores.directorySource;
    var transactions = new TransactionTemplate(new DataSourceTransactionManager(source));
    CountDownLatch held = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    Future<?> holder =
        pool.submit(
            () ->
                transactions.executeWithoutResult(
                    status -> {
                      JdbcClient.create(source)
                          .sql("UPDATE phone_change SET started_at = started_at")
                          .update();
                      held.countDown();
                      await(release);
                    }));
    assertThat(held.await(30, TimeUnit.SECONDS)).isTrue();

    // Both stop at the change's row, the clean-up first.
    Future<?> cleanUp = pool.submit(() -> claims.finish(customer, first, "+84601"));
    Thread.sleep(300);
    var back = pool.submit(() -> claims.claim(customer, "+84600", UUID.randomUUID(), NOW));
    Thread.sleep(300);
    release.countDown();
    holder.get(30, TimeUnit.SECONDS);
    cleanUp.get(30, TimeUnit.SECONDS);

    assertThat(back.get(30, TimeUnit.SECONDS)).isTrue();
    assertThat(numbers(customer)).containsExactlyInAnyOrder("+84600", "+84601");
  }

  /** The transaction of a lost connection can keep its locks for a long time. */
  @Test
  void lockedChangesDoNotHoldUpTheOneBehindThem() {
    for (int i = 0; i < 3; i++) {
      UUID customer = register(700 + i, "JP");
      assertThat(stores.phoneClaims.claim(customer, "+8480" + i, UUID.randomUUID(), NOW)).isTrue();
    }
    var open =
        stores.phoneClaims.unfinished(ShardId.A, NOW, null, 50).stream()
            .map(OpenChange::customerId)
            .toList();
    assertThat(open).hasSize(3);
    // The service's own limit for a statement, only shorter.
    var limited = new HikariConfig();
    ((HikariDataSource) stores.directorySource).copyStateTo(limited);
    limited.setConnectionInitSql("SET statement_timeout = 300");
    try (var directory = new HikariDataSource(limited)) {
      var claims =
          new JdbcPhoneClaims(
              JdbcClient.create(directory),
              new TransactionTemplate(new DataSourceTransactionManager(directory)));
      var passes = service(claims, NOW.plus(Duration.ofHours(1)));
      new TransactionTemplate(new DataSourceTransactionManager(stores.directorySource))
          .executeWithoutResult(
              status -> {
                stores
                    .directorySql()
                    .sql("SELECT 1 FROM phone_change WHERE customer_id IN (:ids) FOR UPDATE")
                    .param("ids", open.subList(0, 2))
                    .query()
                    .listOfRows();

                // A pass takes two changes here, and PostgreSQL cancels both.
                assertThat(passes.settleUnfinished(2)).isZero();
                assertThat(passes.settleUnfinished(2)).isEqualTo(1);
                assertSettled(open.getLast());
              });
      assertThat(passes.settleUnfinished(50)).isEqualTo(2);
    }
    open.forEach(this::assertSettled);
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void settlingWaitsForAnUpdateThatIsStillOpen(boolean commit) throws Exception {
    UUID customer = register(500, "JP");
    var source = stores.shardSources.get(ShardId.A);
    var transactions = new TransactionTemplate(new DataSourceTransactionManager(source));
    var sql = JdbcClient.create(source);
    CountDownLatch updated = new CountDownLatch(1);
    CountDownLatch finish = new CountDownLatch(1);
    Future<?> writer =
        pool.submit(
            () ->
                transactions.executeWithoutResult(
                    status -> {
                      sql.sql("UPDATE customer_account SET phone_number = '501'").update();
                      updated.countDown();
                      await(finish);
                      if (!commit) {
                        status.setRollbackOnly();
                      }
                    }));
    assertThat(updated.await(30, TimeUnit.SECONDS)).isTrue();
    var settle = pool.submit(() -> stores.profiles.get(ShardId.A).settle(customer));

    Thread.sleep(300);
    assertThat(settle.isDone()).isFalse();
    finish.countDown();
    writer.get(30, TimeUnit.SECONDS);

    assertThat(settle.get(30, TimeUnit.SECONDS)).contains(new Phone("+84", commit ? "501" : "500"));
  }

  /** Ten first uploads at once: the account row makes them take turns, so none fails. */
  @Test
  void uploadsAtTheSameMomentLeaveOneWholePicture() throws Exception {
    UUID customer = register(900, "JP");
    var pictures = stores.avatars.get(ShardId.A);
    var start = new CountDownLatch(1);
    List<Future<Boolean>> saves = new ArrayList<>();
    for (int i = 0; i < 10; i++) {
      byte[] image = new byte[51_200];
      Arrays.fill(image, (byte) (200 + i));
      saves.add(
          pool.submit(
              () -> {
                start.await();
                return pictures.save(customer, image, NOW);
              }));
    }
    start.countDown();
    for (var save : saves) {
      assertThat(save.get(30, TimeUnit.SECONDS)).isTrue();
    }

    byte[] kept = pictures.find(customer).orElseThrow();
    byte[] whole = new byte[51_200];
    Arrays.fill(whole, kept[0]);
    assertThat(kept).isEqualTo(whole);
    assertThatThrownBy(() -> pictures.save(customer, new byte[51_201], NOW))
        .isInstanceOf(DataIntegrityViolationException.class);
    assertThat(pictures.find(customer)).hasValue(kept);
    assertThat(pictures.save(UUID.randomUUID(), kept, NOW)).isFalse();
  }

  @Test
  void directoryV3AndShardV7AndV8KeepExistingAccountsAndLetThemMove() {
    var directory = schema("up_dir_" + UUID.randomUUID().toString().replace("-", ""));
    var shard = schema("up_a_" + UUID.randomUUID().toString().replace("-", ""));
    apply(directory, H2Stores.DIRECTORY_MIGRATIONS.subList(0, 2));
    apply(shard, H2Stores.SHARD_MIGRATIONS.subList(0, 6));
    UUID customer = UUID.randomUUID();
    var routes = JdbcClient.create(directory);
    routes
        .sql("INSERT INTO account_route (customer_id, shard_id) VALUES (?, 'A')")
        .param(customer)
        .update();
    var accounts = JdbcClient.create(shard);
    accounts
        .sql(
            """
            INSERT INTO customer_account (customer_id, email, dial_code, phone_number,
                country_of_residence, birthday, passport_number_enc, password_hash, auth_method,
                role, status, created_at, version)
            VALUES (?, 'old@example.com', '+81', '311111111', 'JP', DATE '1990-01-01', '\\x0102',
                'test-hash', 'LOCAL', 'CUSTOMER', 'ACTIVE', now(), 3)
            """)
        .param(customer)
        .update();
    accounts
        .sql(
            """
            INSERT INTO refresh_session (session_id, customer_id, token_hash, family_id, expires_at)
            VALUES (gen_random_uuid(), ?, repeat('0', 64), gen_random_uuid(), now())
            """)
        .param(customer)
        .update();
    var account = accounts.sql("SELECT * FROM customer_account").query().singleRow();
    var session = accounts.sql("SELECT * FROM refresh_session").query().singleRow();

    assertThatThrownBy(() -> JdbcMigrations.requireDirectory(directory))
        .hasMessageContaining("db/directory");
    assertThatThrownBy(() -> JdbcMigrations.requireShard(shard)).hasMessageContaining("db/shard");
    apply(directory, H2Stores.DIRECTORY_MIGRATIONS.subList(2, 3));
    apply(shard, H2Stores.SHARD_MIGRATIONS.subList(6, 8));
    JdbcMigrations.requireDirectory(directory);
    JdbcMigrations.requireShard(shard);

    var upgraded = accounts.sql("SELECT * FROM customer_account").query().singleRow();
    assertThat(upgraded).containsKey("migration_id");
    assertThat(upgraded.remove("migration_id")).isNull();
    assertThat(upgraded).usingRecursiveComparison().isEqualTo(account);
    assertThat(routes.sql("SELECT COUNT(*) FROM migration_journal").query(Integer.class).single())
        .isZero();

    // The account moves as it is, to a shard that was set up with every migration.
    var transactions = new TransactionTemplate(new DataSourceTransactionManager(directory));
    var from =
        new JdbcMovableAccounts(
            new JdbcTemplate(shard),
            new TransactionTemplate(new DataSourceTransactionManager(shard)));
    var target = stores.movable.get(ShardId.B);
    var locator = new JdbcAccountDirectory(routes, transactions);
    var moves =
        new AccountMoveService(
            new JdbcMoveJournal(routes, transactions),
            locator,
            id -> id == ShardId.A ? from : target,
            (type, key) -> {},
            UUID::randomUUID,
            Clock.fixed(NOW, ZoneOffset.UTC),
            Duration.ofSeconds(30));
    var stored = new JdbcProfiles(accounts, transactions).find(customer).orElseThrow();
    assertThat(moves.move(ShardId.A, ShardId.B, stored)).isTrue();

    assertThat(locator.shardOf(customer)).contains(ShardId.B);
    assertThat(accounts.sql("SELECT * FROM customer_account").query().listOfRows()).isEmpty();
    var moved = stores.shardSql(ShardId.B);
    var arrived = moved.sql("SELECT * FROM customer_account").query().singleRow();
    assertThat(arrived.get("version")).isEqualTo(4);
    assertThat(arrived.remove("migration_id")).isNull();
    arrived.put("version", 3);
    assertThat(arrived).usingRecursiveComparison().isEqualTo(account);
    assertThat(moved.sql("SELECT * FROM refresh_session").query().singleRow()).isEqualTo(session);
  }

  /** Two clicks on a new country, other edits, and three devices, all in the same moment. */
  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void nothingIsLostWhenAnAccountMovesWhileItIsUsed(boolean recovering) throws Exception {
    for (int round = 0; round < 10; round++) {
      UUID customer = activated(2000 + round, "JP");
      var sessions = sessions(stores);
      List<SignedIn> devices = new ArrayList<>();
      for (int i = 0; i < 4; i++) {
        devices.add(open(sessions, customer));
      }
      Edit newPhone = phone(3000 + round);
      List<Callable<Object>> tasks = new ArrayList<>();
      tasks.add(() -> profiles.edit(customer, to("KR")));
      tasks.add(() -> profiles.edit(customer, to("KR")));
      tasks.add(() -> profiles.edit(customer, newPhone));
      tasks.add(() -> profiles.edit(customer, new Edit(null, null, "1991-02-03", false, null)));
      tasks.add(() -> profiles.edit(customer, new Edit(null, null, null, true, "P1234567")));
      for (SignedIn device : devices.subList(0, 3)) {
        tasks.add(() -> sessions.refresh(device.refreshToken().value()));
      }
      tasks.add(
          () -> {
            sessions.signOut(devices.get(3).accessToken().value());
            return "signed out";
          });
      if (recovering) {
        // To this recovery every open move looks abandoned, even one that is still running.
        var overtaking = stores.moves(Clock.fixed(NOW.plus(Duration.ofHours(1)), ZoneOffset.UTC));
        for (int i = 0; i < 4; i++) {
          tasks.add(() -> overtaking.settleUnfinished(50));
        }
      }

      List<Object> results = run(tasks);

      assertThat(results.stream().filter(RuntimeException.class::isInstance)).isEmpty();
      var saved = profiles.read(customer).details();
      assertThat(saved.countryOfResidence()).isEqualTo("KR");
      assertThat(saved.phone()).isEqualTo(newPhone.phone());
      assertThat(saved.birthday()).isEqualTo(LocalDate.of(1991, 2, 3));
      assertThat(saved.passportNumber()).isEqualTo("P1234567");
      settleAll();
      assertOnlyIn(ShardId.B, customer);
      assertSettled(customer);
      for (Object result : results) {
        if (result instanceof SignedIn refreshed) {
          sessions.refresh(refreshed.refreshToken().value());
        }
      }
      assertThatThrownBy(() -> sessions.refresh(devices.get(3).refreshToken().value()))
          .isInstanceOfSatisfying(
              SessionFailure.class,
              failure -> assertThat(failure.kind()).isEqualTo(SessionFailure.Kind.UNAUTHENTICATED));
    }
  }

  @Test
  void movesInBothDirectionsEndInOneShard() throws Exception {
    var second = secondInstance();
    for (int round = 0; round < 10; round++) {
      UUID customer = activated(4000 + round, "JP");
      List<Callable<Object>> tasks = new ArrayList<>();
      var overtaking = stores.moves(Clock.fixed(NOW.plus(Duration.ofHours(1)), ZoneOffset.UTC));
      var sessions = sessions(second);
      var request = SignInRequest.byEmail("p" + (4000 + round) + "@example.com", "Synthetic1!");
      for (int i = 0; i < 6; i++) {
        Edit edit = to(i % 2 == 0 ? "KR" : "JP");
        tasks.add(() -> profiles.edit(customer, edit));
        tasks.add(() -> overtaking.settleUnfinished(50));
        tasks.add(() -> recovery.settleUnfinished(50));
        // Another instance signs in at the same time, and its cache names both shards in turn.
        var route = new Route(customer, i % 2 == 0 ? ShardId.A : ShardId.B);
        tasks.add(() -> signIn(second, sessions, route).signIn(request));
      }

      List<Object> results = run(tasks);

      assertThat(results)
          .allMatch(
              r ->
                  r instanceof Profile
                      || r instanceof Integer
                      || r instanceof SignedIn
                      || r instanceof SignInFailure refused
                          && refused.kind() == SignInFailure.Kind.UNAVAILABLE
                      || r instanceof ProfileFailure failure
                          && failure.kind() == ProfileFailure.Kind.UNAVAILABLE);
      settleAll();
      // Whoever was told to be signed in still is, wherever the account has ended.
      for (Object result : results) {
        if (result instanceof SignedIn signedIn) {
          sessions.refresh(signedIn.refreshToken().value());
        }
      }
      String country = profiles.read(customer).details().countryOfResidence();
      assertOnlyIn(ShardId.forResidence(country), customer);
      assertSettled(customer);
    }
  }

  /** The new session is stored before the account freezes, or it is stored in the new shard. */
  @Test
  void aMoveWaitsForASessionThatIsStillBeingStored() throws Exception {
    UUID customer = activated(5000, "JP");
    var move = new Move(UUID.randomUUID(), customer, ShardId.A, ShardId.B);

    var copy =
        whileOpen(
            stores.shardSources.get(ShardId.A),
            true,
            sql -> {
              sql.sql("SELECT 1 FROM customer_account FOR UPDATE").query().listOfRows();
              sql.sql(
                      """
                      INSERT INTO refresh_session
                          (session_id, customer_id, token_hash, family_id, expires_at)
                      VALUES (gen_random_uuid(), ?, repeat('0', 64), gen_random_uuid(), now())
                      """)
                  .param(customer)
                  .update();
            },
            () -> stores.movable.get(ShardId.A).freeze(move, version(ShardId.A, customer)));

    assertThat(copy.orElseThrow().tables().get("refresh_session")).hasSize(1);
  }

  /** Giving up has to wait for a copy that is being written, or the copy would stay behind. */
  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void givingUpWaitsForACopyThatIsStillBeingWritten(boolean commit) throws Exception {
    UUID customer = activated(5100, "JP");
    var stored = stores.profiles.get(ShardId.A).find(customer).orElseThrow();
    var move = new Move(UUID.randomUUID(), customer, ShardId.A, ShardId.B);
    var account = stores.movable.get(ShardId.A).freeze(move, stored.version()).orElseThrow();
    var target = stores.movable.get(ShardId.B);

    whileOpen(
        stores.shardSources.get(ShardId.B),
        commit,
        // Joins the open transaction, so the copy is written but not committed yet.
        sql -> assertThat(target.copy(move, account, stored, NOW)).isTrue(),
        () -> {
          target.discard(move, NOW);
          return true;
        });

    assertThat(stores.has(ShardId.B, customer)).isFalse();
    assertThat(target.copy(move, account, stored, NOW)).isFalse();
    assertThat(stores.has(ShardId.B, customer)).isFalse();
  }

  /** The route and the decision to give up are in the same database, and only one of them wins. */
  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void givingUpWaitsForASwitchThatIsStillOpen(boolean commit) throws Exception {
    UUID customer = activated(5200, "JP");
    var move = new Move(UUID.randomUUID(), customer, ShardId.A, ShardId.B);
    assertThat(stores.moveJournal.start(move, NOW)).isTrue();

    var decided =
        whileOpen(
            stores.directorySource,
            commit,
            sql -> assertThat(stores.moveJournal.switchRoute(move, NOW)).isTrue(),
            () -> stores.moveJournal.decide(move.id()));

    assertThat(decided).contains(commit ? Phase.SWITCHED : Phase.UNDOING);
    assertThat(stores.moveJournal.switchRoute(move, NOW)).isFalse();
    assertThat(stores.directory.shardOf(customer)).contains(commit ? ShardId.B : ShardId.A);
  }

  /**
   * The first instance moves an account back to a shard that it has left before, and stops when the
   * copy is stored. The second instance still has the cached routes from that time.
   */
  @ParameterizedTest
  @CsvSource({"A, true", "A, false", "B, true", "B, false"})
  void anotherInstanceWithAStaleRouteWaitsForTheSwitch(ShardId home, boolean switched)
      throws Exception {
    ShardId away = home == ShardId.A ? ShardId.B : ShardId.A;
    Edit back = to(home == ShardId.A ? "JP" : "KR");
    UUID customer = activated(6000, back.countryOfResidence());
    profiles.edit(customer, to(home == ShardId.A ? "KR" : "JP"));
    var second = secondInstance();
    var sessions = sessions(second);
    var signIn = signIn(second, sessions, new Route(customer, home));
    var device = open(sessions, customer);
    var copied = new CountDownLatch(1);
    var goOn = new CountDownLatch(1);
    var first =
        service(
            stores.phoneClaims,
            moves(
                () -> {
                  copied.countDown();
                  await(goOn);
                  if (!switched) {
                    throw new IllegalStateException("synthetic failure");
                  }
                }),
            NOW);

    var move = pool.submit(() -> first.edit(customer, back));
    assertThat(copied.await(30, TimeUnit.SECONDS)).isTrue();
    var byEmail = SignInRequest.byEmail("p6000@example.com", "Synthetic1!");
    var byPhone = SignInRequest.byPhone("+84", "6000", "Synthetic1!");
    List<Future<SignedIn>> requests =
        List.of(
            pool.submit(() -> patiently(() -> signIn.signIn(byEmail))),
            pool.submit(() -> patiently(() -> signIn.signIn(byPhone))),
            pool.submit(() -> patiently(() -> sessions.refresh(device.refreshToken().value()))));
    Thread.sleep(300);

    // Nobody has been told anything yet, and the copy still has only the session that came along.
    assertThat(requests).noneMatch(Future::isDone);
    assertThat(second.directory.shardOf(customer)).contains(away);
    assertThat(second.has(home, customer)).isTrue();
    var devices = second.shardSql(home).sql("SELECT COUNT(*) FROM refresh_session");
    assertThat(devices.query(Integer.class).single()).isOne();
    goOn.countDown();
    if (switched) {
      assertThat(move.get(30, TimeUnit.SECONDS).details().countryOfResidence())
          .isEqualTo(back.countryOfResidence());
    } else {
      assertThatThrownBy(() -> move.get(30, TimeUnit.SECONDS))
          .hasCauseInstanceOf(ProfileFailure.class);
    }
    for (var request : requests) {
      sessions.refresh(request.get(30, TimeUnit.SECONDS).refreshToken().value());
    }
    assertOnlyIn(switched ? home : away, customer);
  }

  /** Tries again after a 503, because a slow machine can need longer than a request waits. */
  private static SignedIn patiently(Supplier<SignedIn> request) {
    for (int attempt = 0; ; attempt++) {
      try {
        return request.get();
      } catch (SignInFailure | SessionFailure ex) {
        boolean unavailable =
            ex instanceof SignInFailure refused
                ? refused.kind() == SignInFailure.Kind.UNAVAILABLE
                : ((SessionFailure) ex).kind() == SessionFailure.Kind.UNAVAILABLE;
        if (!unavailable || attempt == 9) {
          throw ex;
        }
      }
    }
  }

  /** The link is read before the freeze is committed, and has to notice it afterwards. */
  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void aResetLinkWaitsForAFreezeThatIsStillOpen(boolean commit) throws Exception {
    UUID customer = activated(5300, "JP");
    var source = stores.shardSources.get(ShardId.A);
    var resets =
        new JdbcPasswordResets(
            JdbcClient.create(source),
            new TransactionTemplate(new DataSourceTransactionManager(source)));
    String hash = "0".repeat(64);
    var link = new ActivationToken(hash, NOW.plus(Duration.ofHours(1)));
    var mail = new OutboxMail(UUID.randomUUID(), "p5300@example.com", new byte[] {1});
    assertThat(resets.queue(customer, link, mail, NOW)).isTrue();
    var move = new Move(UUID.randomUUID(), customer, ShardId.A, ShardId.B);
    int version = version(ShardId.A, customer);
    List<Object> changes = new CopyOnWriteArrayList<>();

    Object answer =
        whileOpen(
            source,
            commit,
            // Joins the open transaction, so the account is frozen but not committed yet.
            sql -> assertThat(stores.movable.get(ShardId.A).freeze(move, version)).isPresent(),
            () -> {
              try {
                return resets.complete(
                    hash, "new-hash", Clock.fixed(NOW, ZoneOffset.UTC), changes::add);
              } catch (AccountMoving ex) {
                return "moving";
              }
            });

    assertThat(answer).isEqualTo(commit ? "moving" : true);
    assertThat(changes).hasSize(commit ? 0 : 1);
    var used = stores.shardSql(ShardId.A).sql("SELECT used_at IS NOT NULL FROM one_time_token");
    // The activation link of the registration was never used, so only the reset link counts here.
    assertThat(used.query(Boolean.class).list()).contains(!commit).hasSize(2);
  }

  /** Moves through this instance that stop when the copy is stored, before the switch. */
  private AccountMoveService moves(Runnable beforeTheSwitch) {
    var journal =
        (MoveJournal)
            Proxy.newProxyInstance(
                getClass().getClassLoader(),
                new Class<?>[] {MoveJournal.class},
                (proxy, method, arguments) -> {
                  if (method.getName().equals("switchRoute")) {
                    beforeTheSwitch.run();
                  }
                  try {
                    return method.invoke(stores.moveJournal, arguments);
                  } catch (InvocationTargetException ex) {
                    throw ex.getCause();
                  }
                });
    return new AccountMoveService(
        journal,
        stores.directory,
        stores.movable::get,
        (type, key) -> {},
        UUID::randomUUID,
        Clock.fixed(NOW, ZoneOffset.UTC),
        Duration.ofSeconds(30));
  }

  /** Sign-in through one instance whose cache always has this route. Every password is right. */
  private LocalSignInService signIn(H2Stores instance, SessionService sessions, Route cached) {
    return new LocalSignInService(
        new RouteCache() {
          @Override
          public Optional<Route> find(Identifier type, String key) {
            return Optional.of(cached);
          }

          @Override
          public void remember(Identifier type, String key, Route route) {}

          @Override
          public void forget(Identifier type, String key) {}
        },
        instance.directory::find,
        instance.shards::get,
        (raw, hash) -> true,
        () -> "test-hash",
        new LoginAttempts() {
          @Override
          public Optional<Duration> lockedFor(UUID customerId, Instant now) {
            return Optional.empty();
          }

          @Override
          public Optional<Duration> recordFailure(UUID customerId, Instant now) {
            return Optional.empty();
          }

          @Override
          public Optional<Duration> confirmSuccess(UUID customerId, Instant now) {
            return Optional.empty();
          }

          @Override
          public void clear(UUID customerId) {}
        },
        sessions,
        Clock.fixed(NOW, ZoneOffset.UTC));
  }

  /** Starts a call while a transaction is open, checks that it waits, and ends the transaction. */
  private <T> T whileOpen(
      DataSource source, boolean commit, Consumer<JdbcClient> work, Callable<T> waiting)
      throws Exception {
    CountDownLatch done = new CountDownLatch(1);
    CountDownLatch finish = new CountDownLatch(1);
    var transactions = new TransactionTemplate(new DataSourceTransactionManager(source));
    Future<?> writer =
        pool.submit(
            () ->
                transactions.executeWithoutResult(
                    status -> {
                      work.accept(JdbcClient.create(source));
                      done.countDown();
                      await(finish);
                      if (!commit) {
                        status.setRollbackOnly();
                      }
                    }));
    assertThat(done.await(30, TimeUnit.SECONDS)).isTrue();
    Future<T> result = pool.submit(waiting);
    Thread.sleep(300);
    assertThat(result.isDone()).isFalse();
    finish.countDown();
    writer.get(30, TimeUnit.SECONDS);
    return result.get(30, TimeUnit.SECONDS);
  }

  /** What the scheduled job does, for moves and changes of any age. */
  private void settleAll() {
    stores.moves(Clock.fixed(NOW.plus(Duration.ofHours(1)), ZoneOffset.UTC)).settleUnfinished(50);
    recovery.settleUnfinished(50);
  }

  private void assertOnlyIn(ShardId home, UUID customer) {
    ShardId other = home == ShardId.A ? ShardId.B : ShardId.A;
    assertThat(stores.directory.shardOf(customer)).contains(home);
    assertThat(stores.has(home, customer)).isTrue();
    assertThat(stores.has(other, customer)).isFalse();
    assertThat(
            stores
                .directorySql()
                .sql("SELECT COUNT(*) FROM migration_journal WHERE customer_id = :id")
                .param("id", customer)
                .query(Integer.class)
                .single())
        .isZero();
  }

  private static void apply(DataSource source, List<String> scripts) {
    scripts.forEach(
        script -> new ResourceDatabasePopulator(new ClassPathResource(script)).execute(source));
  }

  private static Edit to(String country) {
    return new Edit(null, country, null, false, null);
  }

  private int version(ShardId shard, UUID customer) {
    return stores.profiles.get(shard).find(customer).orElseThrow().version();
  }

  private UUID activated(int number, String country) {
    UUID customer = register(number, country);
    stores
        .shardSql(ShardId.forResidence(country))
        .sql("UPDATE customer_account SET status = 'ACTIVE' WHERE customer_id = ?")
        .param(customer)
        .update();
    return customer;
  }

  private SignedIn open(SessionService sessions, UUID customer) {
    var identity = new SessionIdentity(customer, "CUSTOMER", profiles.read(customer).email());
    return sessions.open(ShardId.A, identity, "test-hash", NOW);
  }

  private SessionService sessions(H2Stores instance) {
    var random = new SecureRandom();
    Set<UUID> revoked = ConcurrentHashMap.newKeySet();
    return new SessionService(
        instance.directory,
        shard ->
            new JdbcRefreshSessions(
                instance.shardSql(shard),
                new TransactionTemplate(
                    new DataSourceTransactionManager(instance.shardSources.get(shard)))),
        new RevokedIds() {
          @Override
          public boolean anyRevoked(List<UUID> ids) {
            return ids.stream().anyMatch(revoked::contains);
          }

          @Override
          public void revoke(List<UUID> ids, Duration lifetime) {
            revoked.addAll(ids);
          }
        },
        new JweAccessTokens(new byte[32], Duration.ofMinutes(15), random),
        random,
        UUID::randomUUID,
        Clock.fixed(NOW, ZoneOffset.UTC),
        new SessionService.Settings(
            Duration.ofMinutes(15), Duration.ofDays(7), Duration.ofSeconds(10)));
  }

  private void assertSettled(UUID customer) {
    assertThat(numbers(customer)).containsExactly(profiles.read(customer).details().phone().key());
    assertThat(
            stores
                .directorySql()
                .sql("SELECT COUNT(*) FROM phone_change WHERE customer_id = :id")
                .param("id", customer)
                .query(Integer.class)
                .single())
        .isZero();
  }

  private List<String> numbers(UUID customer) {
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

  private static void await(CountDownLatch latch) {
    try {
      latch.await(30, TimeUnit.SECONDS);
    } catch (InterruptedException ex) {
      Thread.currentThread().interrupt();
    }
  }

  private static Edit phone(int number) {
    return new Edit(new Phone("+84", String.valueOf(number)), null, null, false, null);
  }

  private UUID register(int number, String country) {
    var random = new SecureRandom();
    return new LocalRegistrationService(
            stores.directory,
            stores.shards::get,
            raw -> "test-hash",
            new AesGcmSecretSealer(new byte[32], random),
            (purpose, recipient, token) -> true,
            new ActivationTokens(random),
            UUID::randomUUID,
            Clock.fixed(NOW, ZoneOffset.UTC),
            new LocalRegistrationService.Settings(Duration.ofHours(24), Duration.ofMinutes(10)))
        .register(
            new RegistrationForm(
                "p" + number + "@example.com",
                "+84",
                String.valueOf(number),
                country,
                "1990-01-01",
                null,
                "Synthetic1!",
                "Synthetic1!"))
        .customerId();
  }

  private CustomerProfileService service(PhoneClaims claims, Instant now) {
    return service(claims, stores.moves(Clock.fixed(now, ZoneOffset.UTC)), now);
  }

  private CustomerProfileService service(PhoneClaims claims, AccountMoves moves, Instant now) {
    var clock = Clock.fixed(now, ZoneOffset.UTC);
    return new CustomerProfileService(
        stores.directory,
        claims,
        stores.profiles::get,
        moves,
        new AesGcmSecretSealer(new byte[32], new SecureRandom()),
        UUID::randomUUID,
        clock,
        Duration.ofMinutes(2));
  }

  private DataSource schema(String name) {
    var admin = JdbcClient.create(new DriverManagerDataSource(URL, USER, PASSWORD));
    admin.sql("CREATE SCHEMA " + name).update();
    schemas.add(name);
    return pool(name);
  }

  private DataSource pool(String schema) {
    var source = new HikariDataSource();
    source.setJdbcUrl(URL + (URL.contains("?") ? "&" : "?") + "currentSchema=" + schema);
    source.setUsername(USER);
    source.setPassword(PASSWORD);
    source.setMaximumPoolSize(8);
    source.setMinimumIdle(0);
    pools.add(source);
    return source;
  }

  /** Another instance of the service: its own connections to the same databases. */
  private H2Stores secondInstance() {
    return H2Stores.joining(
        pool("pdir_" + suffix),
        Map.of(ShardId.A, pool("pa_" + suffix), ShardId.B, pool("pb_" + suffix)));
  }

  private List<Object> run(List<Callable<Object>> tasks) throws Exception {
    CountDownLatch start = new CountDownLatch(1);
    List<Future<Object>> futures = new ArrayList<>();
    for (Callable<Object> task : tasks) {
      futures.add(
          pool.submit(
              () -> {
                start.await();
                try {
                  return task.call();
                } catch (RuntimeException ex) {
                  return ex;
                }
              }));
    }
    start.countDown();
    List<Object> results = new ArrayList<>();
    for (Future<Object> future : futures) {
      results.add(future.get(60, TimeUnit.SECONDS));
    }
    return results;
  }
}
