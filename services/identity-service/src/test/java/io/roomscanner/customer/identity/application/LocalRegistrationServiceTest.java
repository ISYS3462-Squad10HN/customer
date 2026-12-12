package io.roomscanner.customer.identity.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.roomscanner.customer.identity.adapters.out.crypto.AesGcmSecretSealer;
import io.roomscanner.customer.identity.adapters.out.jdbc.H2Stores;
import io.roomscanner.customer.identity.application.RegistrationFailure.Kind;
import io.roomscanner.customer.identity.application.RegistrationPorts.AccountDirectory;
import io.roomscanner.customer.identity.application.RegistrationPorts.AccountShard;
import io.roomscanner.customer.identity.application.RegistrationPorts.ActivationOutcome;
import io.roomscanner.customer.identity.application.RegistrationPorts.ActivationToken;
import io.roomscanner.customer.identity.application.RegistrationPorts.Conflict;
import io.roomscanner.customer.identity.application.RegistrationPorts.NewAccount;
import io.roomscanner.customer.identity.application.RegistrationPorts.OutboxMail;
import io.roomscanner.customer.identity.application.RegistrationPorts.PendingMail;
import io.roomscanner.customer.identity.domain.RegistrationForm;
import io.roomscanner.customer.identity.domain.RegistrationPolicy;
import io.roomscanner.customer.identity.domain.ShardId;
import java.security.SecureRandom;
import java.sql.Types;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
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

/** Runs the use cases against the real JDBC adapters on H2, with controllable failures. */
class LocalRegistrationServiceTest {
  static final String PASSWORD = "Synthetic1!";
  static final Instant START = Instant.parse("2026-12-12T03:00:00Z");

  H2Stores stores;
  MutableClock clock;
  ToggleDirectory directory;
  ToggleShard shardA;
  ToggleShard shardB;
  RecordingMail mail;
  LocalRegistrationService service;
  ExecutorService pool;

  @BeforeEach
  void setUp() {
    stores = new H2Stores();
    clock = new MutableClock(START);
    directory = new ToggleDirectory(stores.directory);
    shardA = new ToggleShard(stores.shards.get(ShardId.A));
    shardB = new ToggleShard(stores.shards.get(ShardId.B));
    mail = new RecordingMail();
    var random = new SecureRandom();
    service =
        new LocalRegistrationService(
            directory,
            id -> id == ShardId.A ? shardA : shardB,
            raw -> "test-hash-" + raw.length(),
            new AesGcmSecretSealer(new byte[32], random),
            mail,
            new ActivationTokens(random),
            UUID::randomUUID,
            clock,
            new LocalRegistrationService.Settings(Duration.ofHours(24), Duration.ofMinutes(10)));
    pool = Executors.newFixedThreadPool(8);
  }

  @AfterEach
  void tearDown() {
    pool.shutdownNow();
  }

  static RegistrationForm form(String email, String number, String country) {
    return new RegistrationForm(
        email, "+84", number, country, "1998-04-12", "B1234567", PASSWORD, PASSWORD);
  }

  @Test
  void createsAPendingAccountInTheResidenceShardAndSendsTheActivationLink() {
    var registered = service.register(form("Minh_Nguyen@Example.com", "912345678", "JP"));

    assertThat(registered.activationEmailSent()).isTrue();
    var account =
        stores
            .shardSql(ShardId.A)
            .sql(
                "SELECT email, status, password_hash, passport_number_enc,"
                    + " country_of_residence, dial_code FROM customer_account WHERE customer_id ="
                    + " :id")
            .param("id", registered.customerId())
            .query()
            .singleRow();
    assertThat(account.get("EMAIL")).isEqualTo("minh_nguyen@example.com");
    assertThat(account.get("STATUS")).isEqualTo("PENDING_ACTIVATION");
    assertThat(account.get("PASSWORD_HASH")).isEqualTo("test-hash-11").isNotEqualTo(PASSWORD);
    assertThat(new String((byte[]) account.get("PASSPORT_NUMBER_ENC"))).doesNotContain("B1234567");
    // CP-REG-S04: residence JP selects shard A even though the phone code is Vietnam's.
    assertThat(account.get("COUNTRY_OF_RESIDENCE")).isEqualTo("JP");
    assertThat(account.get("DIAL_CODE")).isEqualTo("+84");
    assertThat(count(ShardId.B, "customer_account")).isZero();

    var route =
        stores
            .directorySql()
            .sql("SELECT shard_id FROM account_route WHERE customer_id = :id")
            .param("id", registered.customerId())
            .query()
            .singleRow();
    assertThat(route.get("SHARD_ID")).isEqualTo("A");
    assertThat(routeState(registered.customerId())).isEqualTo("COMMITTED");
    assertThat(
            stores
                .directorySql()
                .sql("SELECT normalized_value FROM login_identifier ORDER BY identifier_type")
                .query(String.class)
                .list())
        .containsExactly("minh_nguyen@example.com", "+84912345678");

    assertThat(mail.sent).singleElement().satisfies(m -> assertThat(m.token()).startsWith("A."));
    // Once delivered, the raw token is no longer stored anywhere.
    assertThat(
            stores
                .shardSql(ShardId.A)
                .sql("SELECT COUNT(*) FROM outbox WHERE sealed_token IS NULL")
                .query(Integer.class)
                .single())
        .isOne();
  }

  @Test
  void activatesOnceAndAReplayCannotChangeTheAccount() {
    var registered = service.register(form("a@example.com", "111", "KR"));
    String token = mail.sent.getFirst().token();

    service.activate(token);
    assertThat(status(ShardId.B, registered.customerId())).isEqualTo("ACTIVE");

    assertFailure(() -> service.activate(token), Kind.TOKEN_GONE);
    assertThat(status(ShardId.B, registered.customerId())).isEqualTo("ACTIVE");
  }

  @Test
  void anExpiredLinkIsGoneAndLeavesTheAccountPending() {
    var registered = service.register(form("a@example.com", "111", "KR"));
    clock.advance(Duration.ofHours(24));

    assertFailure(() -> service.activate(mail.sent.getFirst().token()), Kind.TOKEN_GONE);
    assertThat(status(ShardId.B, registered.customerId())).isEqualTo("PENDING_ACTIVATION");
  }

  @Test
  void malformedAndUnknownTokensAreRejectedWithoutTouchingAccounts() {
    for (String bad :
        new String[] {null, "", "short", "C." + "a".repeat(43), "A." + "a".repeat(42), "A-x"}) {
      assertFailure(() -> service.activate(bad), Kind.MALFORMED_TOKEN);
    }
    assertFailure(() -> service.activate("A." + "a".repeat(43)), Kind.TOKEN_GONE);
  }

  @Test
  void concurrentActivationsOfOneTokenActivateExactlyOnce() throws Exception {
    service.register(form("a@example.com", "111", "JP"));
    String token = mail.sent.getFirst().token();
    List<Object> outcomes = race(8, () -> attempt(() -> service.activate(token)));
    assertThat(outcomes).filteredOn("OK"::equals).hasSize(1);
    assertThat(outcomes).filteredOn(Kind.TOKEN_GONE::equals).hasSize(7);
  }

  @Test
  void rejectsADuplicateEmailIgnoringCaseAndADuplicatePhone() {
    service.register(form("Same@Example.com", "111", "JP"));

    assertFailure(() -> service.register(form("same@example.com", "222", "KR")), Kind.EMAIL_TAKEN);
    assertFailure(() -> service.register(form("other@example.com", "111", "KR")), Kind.PHONE_TAKEN);
    assertThat(count(ShardId.A, "customer_account") + count(ShardId.B, "customer_account")).isOne();
    assertThat(
            stores
                .directorySql()
                .sql("SELECT COUNT(*) FROM account_route")
                .query(Integer.class)
                .single())
        .isOne();
  }

  @Test
  void concurrentRegistrationsOfOneEmailCreateOneAccount() throws Exception {
    List<Object> outcomes = new ArrayList<>();
    int[] phone = {100};
    List<Callable<Object>> tasks = new ArrayList<>();
    for (int i = 0; i < 8; i++) {
      String number = String.valueOf(phone[0]++);
      String country = i % 2 == 0 ? "JP" : "KR";
      tasks.add(() -> attempt(() -> service.register(form("race@example.com", number, country))));
    }
    outcomes.addAll(raceAll(tasks));

    assertThat(outcomes).filteredOn("OK"::equals).hasSize(1);
    assertThat(outcomes).filteredOn(Kind.EMAIL_TAKEN::equals).hasSize(7);
    assertThat(count(ShardId.A, "customer_account") + count(ShardId.B, "customer_account")).isOne();
  }

  @Test
  void aMailOutageLeavesARecoverableAccountAndTheRelayDeliversTheSameLink() {
    mail.failing = true;
    var registered = service.register(form("a@example.com", "111", "JP"));
    assertThat(registered.activationEmailSent()).isFalse();
    assertThat(mail.sent).isEmpty();

    // Retrying the form cannot create a second account.
    assertFailure(() -> service.register(form("a@example.com", "111", "JP")), Kind.EMAIL_TAKEN);
    assertThat(service.retryPendingMail(10)).isZero();
    assertThat(
            stores
                .shardSql(ShardId.A)
                .sql("SELECT attempts FROM outbox")
                .query(Integer.class)
                .single())
        .isEqualTo(2);

    mail.failing = false;
    assertThat(service.retryPendingMail(10)).isOne();
    assertThat(service.retryPendingMail(10)).isZero();
    service.activate(mail.sent.getFirst().token());
    assertThat(status(ShardId.A, registered.customerId())).isEqualTo("ACTIVE");
  }

  @Test
  void aMailProviderExceptionIsTreatedAsNotSent() {
    mail.throwing = true;
    assertThat(service.register(form("a@example.com", "111", "JP")).activationEmailSent())
        .isFalse();
  }

  @Test
  void aShardFailureReleasesTheReservationSoTheCustomerCanRetry() {
    shardA.failCreate = true;
    assertFailure(() -> service.register(form("a@example.com", "111", "JP")), Kind.UNAVAILABLE);
    assertThat(
            stores
                .directorySql()
                .sql("SELECT COUNT(*) FROM login_identifier")
                .query(Integer.class)
                .single())
        .isZero();

    shardA.failCreate = false;
    assertThat(service.register(form("a@example.com", "111", "JP")).customerId()).isNotNull();
  }

  @Test
  void aLostRouteCommitIsRepairedWhenTheIdentifierIsUsedAgain() {
    directory.failCommit = true;
    var registered = service.register(form("a@example.com", "111", "JP"));
    directory.failCommit = false;
    assertThat(routeState(registered.customerId())).isEqualTo("RESERVED");

    clock.advance(Duration.ofMinutes(11));
    assertFailure(() -> service.register(form("a@example.com", "222", "KR")), Kind.EMAIL_TAKEN);
    assertThat(routeState(registered.customerId())).isEqualTo("COMMITTED");
    assertThat(count(ShardId.B, "customer_account")).isZero();
  }

  @Test
  void anAbandonedReservationIsReleasedOnlyAfterItIsStale() {
    UUID orphan = UUID.randomUUID();
    insertReservation(orphan, "a@example.com", START);

    assertFailure(() -> service.register(form("a@example.com", "111", "JP")), Kind.EMAIL_TAKEN);

    clock.advance(Duration.ofMinutes(10));
    var registered = service.register(form("a@example.com", "111", "JP"));
    assertThat(routeState(orphan)).isNull();
    assertThat(routeState(registered.customerId())).isEqualTo("COMMITTED");
  }

  @Test
  void anUnavailableDirectoryFailsWithoutWritingAnAccount() {
    directory.failReserve = true;
    assertFailure(() -> service.register(form("a@example.com", "111", "JP")), Kind.UNAVAILABLE);
    assertThat(count(ShardId.A, "customer_account")).isZero();
  }

  @Test
  void invalidFieldsAreRejectedBeforeAnyStoreIsTouched() {
    directory.failReserve = true;
    assertThatThrownBy(() -> service.register(form("bad", "111", "JP")))
        .isInstanceOf(RegistrationPolicy.Invalid.class);
  }

  // ---- helpers ----

  private void insertReservation(UUID customerId, String emailKey, Instant at) {
    var sql = stores.directorySql();
    sql.sql("INSERT INTO account_route (customer_id, shard_id) VALUES (:id, 'A')")
        .param("id", customerId)
        .update();
    sql.sql("INSERT INTO registration_reservation (customer_id, reserved_at) VALUES (:id, :at)")
        .param("id", customerId)
        .param("at", at.atOffset(ZoneOffset.UTC), Types.TIMESTAMP_WITH_TIMEZONE)
        .update();
    sql.sql(
            "INSERT INTO login_identifier (identifier_type, normalized_value, customer_id)"
                + " VALUES ('EMAIL', :value, :id)")
        .param("value", emailKey)
        .param("id", customerId)
        .update();
  }

  private String routeState(UUID customerId) {
    return stores
        .directorySql()
        .sql(
            "SELECT CASE WHEN p.customer_id IS NULL THEN 'COMMITTED' ELSE 'RESERVED' END"
                + " FROM account_route r LEFT JOIN registration_reservation p"
                + " ON p.customer_id = r.customer_id WHERE r.customer_id = :id")
        .param("id", customerId)
        .query(String.class)
        .optional()
        .orElse(null);
  }

  private String status(ShardId shard, UUID customerId) {
    return stores.shards.get(shard).status(customerId);
  }

  private int count(ShardId shard, String table) {
    return stores
        .shardSql(shard)
        .sql("SELECT COUNT(*) FROM " + table)
        .query(Integer.class)
        .single();
  }

  private static void assertFailure(Runnable action, Kind kind) {
    assertThatThrownBy(action::run)
        .isInstanceOfSatisfying(
            RegistrationFailure.class, failure -> assertThat(failure.kind()).isEqualTo(kind));
  }

  private static Object attempt(Runnable action) {
    try {
      action.run();
      return "OK";
    } catch (RegistrationFailure failure) {
      return failure.kind();
    }
  }

  private List<Object> race(int count, Callable<Object> task) throws Exception {
    return raceAll(Collections.nCopies(count, task));
  }

  private List<Object> raceAll(List<Callable<Object>> tasks) throws Exception {
    var start = new CountDownLatch(1);
    List<Future<Object>> futures = new ArrayList<>();
    for (Callable<Object> task : tasks) {
      futures.add(
          pool.submit(
              () -> {
                start.await();
                return task.call();
              }));
    }
    start.countDown();
    List<Object> results = new ArrayList<>();
    for (Future<Object> future : futures) {
      results.add(future.get(30, TimeUnit.SECONDS));
    }
    return results;
  }

  static final class MutableClock extends Clock {
    private volatile Instant now;

    MutableClock(Instant now) {
      this.now = now;
    }

    void advance(Duration duration) {
      now = now.plus(duration);
    }

    @Override
    public ZoneId getZone() {
      return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
      return this;
    }

    @Override
    public Instant instant() {
      return now;
    }
  }

  record SentMail(String recipient, String token) {}

  static final class RecordingMail implements RegistrationPorts.ActivationMail {
    final List<SentMail> sent = Collections.synchronizedList(new ArrayList<>());
    volatile boolean failing;
    volatile boolean throwing;

    @Override
    public boolean send(String recipient, String activationToken) {
      if (throwing) {
        throw new IllegalStateException("synthetic mail provider failure");
      }
      if (failing) {
        return false;
      }
      sent.add(new SentMail(recipient, activationToken));
      return true;
    }
  }

  static final class ToggleDirectory implements AccountDirectory {
    private final AccountDirectory delegate;
    volatile boolean failReserve;
    volatile boolean failCommit;

    ToggleDirectory(AccountDirectory delegate) {
      this.delegate = delegate;
    }

    @Override
    public Optional<Conflict> reserve(
        UUID customerId, ShardId shard, String emailKey, String phoneKey, Instant now) {
      if (failReserve) {
        throw new IllegalStateException("synthetic directory outage");
      }
      return delegate.reserve(customerId, shard, emailKey, phoneKey, now);
    }

    @Override
    public void commit(UUID customerId) {
      if (failCommit) {
        throw new IllegalStateException("synthetic commit failure");
      }
      delegate.commit(customerId);
    }

    @Override
    public boolean release(UUID customerId) {
      return delegate.release(customerId);
    }
  }

  static final class ToggleShard implements AccountShard {
    private final AccountShard delegate;
    volatile boolean failCreate;

    ToggleShard(AccountShard delegate) {
      this.delegate = delegate;
    }

    @Override
    public void createPending(NewAccount account, ActivationToken token, OutboxMail mail) {
      if (failCreate) {
        throw new IllegalStateException("synthetic shard outage");
      }
      delegate.createPending(account, token, mail);
    }

    @Override
    public boolean exists(UUID customerId) {
      return delegate.exists(customerId);
    }

    @Override
    public ActivationOutcome consumeActivation(String tokenHash, Instant now) {
      return delegate.consumeActivation(tokenHash, now);
    }

    @Override
    public List<PendingMail> pendingMail(int limit) {
      return delegate.pendingMail(limit);
    }

    @Override
    public void markSent(UUID messageId, Instant now) {
      delegate.markSent(messageId, now);
    }

    @Override
    public void recordFailedAttempt(UUID messageId) {
      delegate.recordFailedAttempt(messageId);
    }
  }
}
