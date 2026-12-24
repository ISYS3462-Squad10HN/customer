package io.roomscanner.customer.identity.adapters.out.jdbc;

import static org.assertj.core.api.Assertions.assertThat;

import io.roomscanner.customer.identity.adapters.out.crypto.AesGcmSecretSealer;
import io.roomscanner.customer.identity.application.ActivationTokens;
import io.roomscanner.customer.identity.application.LocalRegistrationService;
import io.roomscanner.customer.identity.application.RegistrationFailure;
import io.roomscanner.customer.identity.application.RegistrationPorts.AbandonedRegistration;
import io.roomscanner.customer.identity.application.RegistrationPorts.AccountMail;
import io.roomscanner.customer.identity.application.RegistrationPorts.ActivationToken;
import io.roomscanner.customer.identity.application.RegistrationPorts.Fate;
import io.roomscanner.customer.identity.application.RegistrationPorts.NewAccount;
import io.roomscanner.customer.identity.application.RegistrationPorts.OutboxMail;
import io.roomscanner.customer.identity.application.SessionPorts.RefreshSession;
import io.roomscanner.customer.identity.application.SessionPorts.Rotation;
import io.roomscanner.customer.identity.application.SessionPorts.RotationOutcome;
import io.roomscanner.customer.identity.domain.RegistrationForm;
import io.roomscanner.customer.identity.domain.ShardId;
import java.security.SecureRandom;
import java.sql.Types;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Cross-store guarantees on real PostgreSQL (#191 review): row locks, unique constraints and the
 * registration fence behave differently in H2. CI supplies a disposable database through
 * IDENTITY_TEST_JDBC_URL, _USER and _PASSWORD; without it these tests are skipped. Synthetic data.
 */
@EnabledIfEnvironmentVariable(named = "IDENTITY_TEST_JDBC_URL", matches = ".+")
class PostgresRegistrationTest {
  private static final String URL = System.getenv("IDENTITY_TEST_JDBC_URL");
  private static final String USER = System.getenv("IDENTITY_TEST_JDBC_USER");
  private static final String PASSWORD = System.getenv("IDENTITY_TEST_JDBC_PASSWORD");
  private static final Instant NOW = Instant.parse("2026-12-17T03:00:00Z");

  private final String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 12);
  private final List<String> schemas = new ArrayList<>();
  private H2Stores stores;
  private ExecutorService pool;

  @BeforeEach
  void setUp() {
    DataSource directory = schema("dir_" + suffix);
    stores =
        H2Stores.using(
            directory, Map.of(ShardId.A, schema("a_" + suffix), ShardId.B, schema("b_" + suffix)));
    pool = Executors.newFixedThreadPool(16);
  }

  @AfterEach
  void tearDown() {
    pool.shutdownNow();
    var admin = JdbcClient.create(new DriverManagerDataSource(URL, USER, PASSWORD));
    for (String schema : schemas) {
      admin.sql("DROP SCHEMA IF EXISTS " + schema + " CASCADE").update();
    }
  }

  /** #19: one link changes the password once, and no session survives or slips in behind it. */
  @Test
  void concurrentResetsUseALinkOnceAndNoOldSessionSurvives() throws Exception {
    UUID id =
        service(Clock.fixed(NOW, ZoneOffset.UTC))
            .register(
                new RegistrationForm(
                    "reset@example.com",
                    "+81",
                    "312345679",
                    "JP",
                    "1990-01-01",
                    null,
                    "Synthetic1!",
                    "Synthetic1!"))
            .customerId();
    var sql = stores.shardSql(ShardId.A);
    sql.sql("UPDATE customer_account SET status = 'ACTIVE'").update();
    String oldHash =
        sql.sql("SELECT password_hash FROM customer_account").query(String.class).single();
    var transactions =
        new TransactionTemplate(
            new DataSourceTransactionManager(stores.shardSources.get(ShardId.A)));
    var sessions = new JdbcRefreshSessions(sql, transactions);
    var resets = new JdbcPasswordResets(sql, transactions);
    String link = ActivationTokens.hash("synthetic-reset");
    assertThat(
            resets.queue(
                id,
                new ActivationToken(link, NOW.plusSeconds(3600)),
                new OutboxMail(UUID.randomUUID(), "reset@example.com", new byte[] {1}),
                NOW))
        .isTrue();

    List<Callable<Object>> tasks = new ArrayList<>();
    for (int i = 0; i < 6; i++) {
      String newHash = "synthetic-hash-" + i;
      tasks.add(
          () -> resets.complete(link, newHash, Clock.fixed(NOW, ZoneOffset.UTC), change -> {}));
      UUID family = UUID.randomUUID();
      tasks.add(
          () -> {
            sessions.open(
                new RefreshSession(
                    UUID.randomUUID(),
                    id,
                    ActivationTokens.hash(family.toString()),
                    family,
                    NOW.plusSeconds(3600)),
                oldHash,
                NOW);
            return "sign-in";
          });
    }

    assertThat(run(tasks).stream().filter(Boolean.TRUE::equals).count()).isEqualTo(1);
    assertThat(
            sql.sql("SELECT COUNT(*) FROM refresh_session WHERE revoked_at IS NULL")
                .query(Integer.class)
                .single())
        .isZero();
  }

  /** #82: a concurrent retry never creates a second successor, and sign-out always wins. */
  @Test
  void concurrentRefreshesCreateOneSuccessorAndNoneSurvivesSignOut() throws Exception {
    UUID id =
        service(Clock.fixed(NOW, ZoneOffset.UTC))
            .register(
                new RegistrationForm(
                    "session@example.com",
                    "+81",
                    "312345678",
                    "JP",
                    "1998-04-12",
                    null,
                    "Synthetic1!",
                    "Synthetic1!"))
            .customerId();
    var sql = stores.shardSql(ShardId.A);
    sql.sql("UPDATE customer_account SET status = 'ACTIVE'").update();
    var source = stores.shardSources.get(ShardId.A);
    var sessions =
        new JdbcRefreshSessions(
            sql, new TransactionTemplate(new DataSourceTransactionManager(source)));

    for (boolean signOut : new boolean[] {false, true}) {
      UUID family = UUID.randomUUID();
      String hash = ActivationTokens.hash(family.toString());
      sessions.open(
          new RefreshSession(UUID.randomUUID(), id, hash, family, NOW.plusSeconds(3600)),
          sql.sql("SELECT password_hash FROM customer_account").query(String.class).single(),
          NOW);
      List<Callable<Object>> tasks = new ArrayList<>();
      for (int i = 0; i < 12; i++) {
        String successor = ActivationTokens.hash(family + "." + i);
        tasks.add(
            () ->
                sessions.rotate(
                    id,
                    hash,
                    UUID.randomUUID(),
                    successor,
                    Clock.fixed(NOW, ZoneOffset.UTC),
                    Duration.ofSeconds(10)));
      }
      if (signOut) {
        tasks.add(
            () -> {
              sessions.revokeFamily(id, family, NOW);
              return "signed out";
            });
      }
      long rotated =
          run(tasks).stream()
              .filter(Rotation.class::isInstance)
              .filter(result -> ((Rotation) result).outcome() == RotationOutcome.ROTATED)
              .count();
      int live =
          sql.sql(
                  "SELECT COUNT(*) FROM refresh_session WHERE family_id = :f AND revoked_at IS"
                      + " NULL")
              .param("f", family)
              .query(Integer.class)
              .single();
      if (signOut) {
        assertThat(rotated).isLessThanOrEqualTo(1);
        assertThat(live).isZero();
      } else {
        assertThat(rotated).isEqualTo(1);
        assertThat(live).isEqualTo(1);
      }
    }
  }

  @Test
  void concurrentRegistrationsOfOneIdentifierCreateOneAccountAcrossBothShards() throws Exception {
    var service = service(Clock.fixed(NOW, ZoneOffset.UTC));
    List<Callable<Object>> tasks = new ArrayList<>();
    for (int i = 0; i < 16; i++) {
      // Alternate residence so the racing writers target different shards.
      String country = i % 2 == 0 ? "JP" : "KR";
      String phone = String.valueOf(100 + i);
      tasks.add(
          () ->
              service.register(
                  new RegistrationForm(
                      "Same@Example.com",
                      "+84",
                      phone,
                      country,
                      "1998-04-12",
                      null,
                      "Synthetic1!",
                      "Synthetic1!")));
    }
    List<Object> results = run(tasks);

    assertThat(results.stream().filter(LocalRegistrationService.Registered.class::isInstance))
        .hasSize(1);
    assertThat(results.stream().filter(RegistrationFailure.class::isInstance)).hasSize(15);
    assertThat(count(ShardId.A) + count(ShardId.B)).isEqualTo(1);
    assertThat(
            stores
                .directorySql()
                .sql("SELECT COUNT(*) FROM registration_reservation")
                .query(Integer.class)
                .single())
        .isZero();
  }

  @Test
  void settleWaitsForAnOpenWriterAndRespectsItsCommit() throws Exception {
    assertThat(settleAgainstOpenWriter(true)).isEqualTo(Fate.CREATED);
  }

  @Test
  void settleWaitsForAnOpenWriterAndAbandonsAfterItsRollback() throws Exception {
    assertThat(settleAgainstOpenWriter(false)).isEqualTo(Fate.ABANDONED);
  }

  @Test
  void recoveryRacingASlowWriterNeverLeavesAnAccountWithoutItsFence() throws Exception {
    var shard = stores.shards.get(ShardId.A);
    for (int round = 0; round < 20; round++) {
      int attempt = round;
      UUID id = UUID.randomUUID();
      CountDownLatch start = new CountDownLatch(1);
      Future<Object> writer =
          pool.submit(
              () -> {
                start.await();
                try {
                  shard.createPending(account(id, attempt), token(), mail());
                  return Fate.CREATED;
                } catch (AbandonedRegistration abandoned) {
                  return Fate.ABANDONED;
                }
              });
      Future<Fate> recovery =
          pool.submit(
              () -> {
                start.await();
                return shard.settle(id, NOW);
              });
      start.countDown();
      Object written = writer.get(30, TimeUnit.SECONDS);
      Fate settled = recovery.get(30, TimeUnit.SECONDS);

      // Both sides agree, and an account exists exactly when the writer won.
      assertThat(written).isEqualTo(settled);
      assertThat(exists(ShardId.A, id)).isEqualTo(settled == Fate.CREATED);
    }
  }

  @Test
  void theFenceMigrationMarksExistingAccountsAsCreated() {
    var service = service(Clock.fixed(NOW, ZoneOffset.UTC));
    var registered =
        service.register(
            new RegistrationForm(
                "a@example.com",
                "+84",
                "111",
                "JP",
                "1998-04-12",
                null,
                "Synthetic1!",
                "Synthetic1!"));
    assertThat(stores.shards.get(ShardId.A).settle(registered.customerId(), NOW))
        .isEqualTo(Fate.CREATED);
  }

  @Test
  void activationAndResendsTakeTurnsWithoutDeadlock() throws Exception {
    for (int round = 0; round < 20; round++) {
      List<String> sent = java.util.Collections.synchronizedList(new ArrayList<>());
      var service = service(Clock.fixed(NOW, ZoneOffset.UTC), sent);
      String email = "resend" + round + "@example.com";
      var registered =
          service.register(
              new RegistrationForm(
                  email,
                  "+84",
                  String.valueOf(700 + round),
                  "JP",
                  "1998-04-12",
                  null,
                  "Synthetic1!",
                  "Synthetic1!"));
      String first = sent.getFirst();
      List<Callable<Object>> tasks = new ArrayList<>();
      tasks.add(
          () -> {
            service.activate(first);
            return "ACTIVATED";
          });
      for (int i = 0; i < 7; i++) {
        tasks.add(
            () -> {
              service.resendActivation(email);
              return "ACCEPTED";
            });
      }
      boolean activated = run(tasks).contains("ACTIVATED");
      int delivered = service.retryPendingMail(10);

      // Either activation won and nothing is queued, or one replacement was queued and it works.
      assertThat(delivered).isEqualTo(activated ? 0 : 1);
      if (!activated) {
        service.activate(sent.getLast());
      }
      assertThat(stores.shards.get(ShardId.A).status(registered.customerId())).isEqualTo("ACTIVE");
    }
  }

  private Fate settleAgainstOpenWriter(boolean commit) throws Exception {
    UUID id = UUID.randomUUID();
    DataSource source = stores.shardSources.get(ShardId.A);
    var transactions = new TransactionTemplate(new DataSourceTransactionManager(source));
    var sql = JdbcClient.create(source);
    CountDownLatch claimed = new CountDownLatch(1);
    CountDownLatch finish = new CountDownLatch(1);
    Future<?> writer =
        pool.submit(
            () ->
                transactions.executeWithoutResult(
                    status -> {
                      sql.sql(
                              "INSERT INTO registration_fence (customer_id, outcome, decided_at)"
                                  + " VALUES (:id, 'CREATED', :at)")
                          .param("id", id)
                          .param("at", NOW.atOffset(ZoneOffset.UTC), Types.TIMESTAMP_WITH_TIMEZONE)
                          .update();
                      claimed.countDown();
                      try {
                        finish.await(30, TimeUnit.SECONDS);
                      } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                      }
                      if (!commit) {
                        status.setRollbackOnly();
                      }
                    }));
    assertThat(claimed.await(30, TimeUnit.SECONDS)).isTrue();
    Future<Fate> settle = pool.submit(() -> stores.shards.get(ShardId.A).settle(id, NOW));

    // The writer's uncommitted row blocks the settle until the writer finishes.
    Thread.sleep(500);
    assertThat(settle.isDone()).isFalse();
    finish.countDown();
    writer.get(30, TimeUnit.SECONDS);
    return settle.get(30, TimeUnit.SECONDS);
  }

  private LocalRegistrationService service(Clock clock) {
    return service(clock, new ArrayList<>());
  }

  @Test
  void concurrentRelaysDeliverOneMessageOutsideTheClaimTransaction() throws Exception {
    var clock = Clock.fixed(NOW, ZoneOffset.UTC);
    service(clock, (purpose, to, token) -> false)
        .register(
            new RegistrationForm(
                "relay@example.com",
                "+81",
                "312345679",
                "JP",
                "1990-01-01",
                null,
                "Synthetic1!",
                "Synthetic1!"));
    var started = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var sends = new AtomicInteger();
    AccountMail sender =
        (purpose, to, token) -> {
          sends.incrementAndGet();
          started.countDown();
          try {
            return release.await(10, TimeUnit.SECONDS);
          } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return false;
          }
        };
    var first = pool.submit(() -> service(clock, sender).retryPendingMail(10));
    try {
      assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
      var second = pool.submit(() -> service(clock, sender).retryPendingMail(10));
      assertThat(second.get(5, TimeUnit.SECONDS)).isZero();
      assertThat(
              stores
                  .shardSql(ShardId.A)
                  .sql(
                      "SELECT COUNT(*) FROM outbox WHERE mail_claim IS NOT NULL AND sent_at IS"
                          + " NULL")
                  .query(Integer.class)
                  .single())
          .isOne();
    } finally {
      release.countDown();
    }
    assertThat(first.get(5, TimeUnit.SECONDS)).isOne();
    assertThat(sends.get()).isOne();
    assertThat(service(clock, sender).retryPendingMail(10)).isZero();
  }

  private LocalRegistrationService service(Clock clock, List<String> sent) {
    return service(clock, (purpose, recipient, token) -> sent.add(token));
  }

  private LocalRegistrationService service(Clock clock, AccountMail sender) {
    var random = new SecureRandom();
    return new LocalRegistrationService(
        stores.directory,
        stores.shards::get,
        raw -> "test-hash-" + raw.length(),
        new AesGcmSecretSealer(new byte[32], random),
        sender,
        new ActivationTokens(random),
        UUID::randomUUID,
        clock,
        new LocalRegistrationService.Settings(Duration.ofHours(24), Duration.ofMinutes(10)));
  }

  private DataSource schema(String name) {
    var admin = JdbcClient.create(new DriverManagerDataSource(URL, USER, PASSWORD));
    admin.sql("CREATE SCHEMA " + name).update();
    schemas.add(name);
    String separator = URL.contains("?") ? "&" : "?";
    return new DriverManagerDataSource(URL + separator + "currentSchema=" + name, USER, PASSWORD);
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

  private int count(ShardId shard) {
    return stores
        .shardSql(shard)
        .sql("SELECT COUNT(*) FROM customer_account")
        .query(Integer.class)
        .single();
  }

  private boolean exists(ShardId shard, UUID id) {
    return stores
            .shardSql(shard)
            .sql("SELECT COUNT(*) FROM customer_account WHERE customer_id = :id")
            .param("id", id)
            .query(Integer.class)
            .single()
        == 1;
  }

  private static NewAccount account(UUID id, int round) {
    return new NewAccount(
        id,
        "slow" + round + "@example.com",
        "+84",
        String.valueOf(500 + round),
        "JP",
        LocalDate.of(1998, 4, 12),
        null,
        "h",
        NOW);
  }

  private static ActivationToken token() {
    String hash = UUID.randomUUID().toString().replace("-", "");
    return new ActivationToken(hash + hash, NOW.plusSeconds(60));
  }

  private static OutboxMail mail() {
    return new OutboxMail(UUID.randomUUID(), "slow@example.com", new byte[] {1});
  }
}
