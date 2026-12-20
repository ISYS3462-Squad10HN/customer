package io.roomscanner.customer.identity.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.roomscanner.customer.identity.adapters.out.crypto.AesGcmSecretSealer;
import io.roomscanner.customer.identity.adapters.out.jdbc.H2Stores;
import io.roomscanner.customer.identity.adapters.out.jdbc.JdbcPasswordResets;
import io.roomscanner.customer.identity.adapters.out.jdbc.JdbcRefreshSessions;
import io.roomscanner.customer.identity.adapters.out.token.JweAccessTokens;
import io.roomscanner.customer.identity.application.LocalRegistrationServiceTest.MutableClock;
import io.roomscanner.customer.identity.application.LocalSignInService.SignedIn;
import io.roomscanner.customer.identity.application.LocalSignInServiceTest.WindowAttempts;
import io.roomscanner.customer.identity.application.PasswordResetPorts.ConfirmFailure;
import io.roomscanner.customer.identity.application.RegistrationFailure.Kind;
import io.roomscanner.customer.identity.application.RegistrationPorts.MailPurpose;
import io.roomscanner.customer.identity.application.SessionServiceTest.MapRevokedIds;
import io.roomscanner.customer.identity.application.SignInPorts.SessionIdentity;
import io.roomscanner.customer.identity.domain.FieldIssue;
import io.roomscanner.customer.identity.domain.RegistrationForm;
import io.roomscanner.customer.identity.domain.RegistrationPolicy;
import io.roomscanner.customer.identity.domain.ShardId;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.TransactionSystemException;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.transaction.support.TransactionTemplate;

/** Password reset (#19) on the owned H2 stores. The Redis stores are in-memory fakes. */
class PasswordResetServiceTest {
  static final Instant START = Instant.parse("2026-12-20T03:00:00Z");
  static final String EMAIL = "a@example.com";
  static final String OLD = "Synthetic1!";
  static final String NEW = "Synthetic2!";

  /** What happens when the transaction reaches its commit. Both faults throw the same error. */
  enum CommitFault {
    NONE,
    ROLLED_BACK,
    ACKNOWLEDGEMENT_LOST
  }

  record Sent(MailPurpose purpose, String recipient, String token) {}

  H2Stores stores;
  MutableClock clock;
  WindowAttempts attempts;
  MapRevokedIds revoked;
  List<Sent> sent;
  JweAccessTokens accessTokens;
  LocalRegistrationService registration;
  SessionService sessions;
  PasswordResetService resets;
  boolean directoryDown;
  boolean shardDown;
  CommitFault commitFault = CommitFault.NONE;
  UUID id;

  @BeforeEach
  void setUp() {
    stores = new H2Stores();
    clock = new MutableClock(START);
    attempts = new WindowAttempts();
    revoked = new MapRevokedIds();
    sent = new ArrayList<>();
    var random = new SecureRandom();
    var sealer = new AesGcmSecretSealer(new byte[32], random);
    accessTokens = new JweAccessTokens(new byte[32], Duration.ofMinutes(15), random);
    registration =
        new LocalRegistrationService(
            stores.directory,
            stores.shards::get,
            raw -> "h:" + raw,
            sealer,
            (purpose, recipient, token) -> sent.add(new Sent(purpose, recipient, token)),
            new ActivationTokens(random),
            UUID::randomUUID,
            clock,
            new LocalRegistrationService.Settings(Duration.ofHours(24), Duration.ofMinutes(10)));
    sessions =
        new SessionService(
            stores.directory,
            shard -> new JdbcRefreshSessions(stores.shardSql(shard), transactions(shard)),
            revoked,
            accessTokens,
            random,
            UUID::randomUUID,
            clock,
            new SessionService.Settings(
                Duration.ofMinutes(15), Duration.ofDays(7), Duration.ofSeconds(10)));
    resets =
        new PasswordResetService(
            email -> {
              if (directoryDown) {
                throw new IllegalStateException("synthetic directory outage");
              }
              return stores.directory.locate(email);
            },
            shard -> new JdbcPasswordResets(stores.shardSql(shard), faultyCommits(shard)),
            raw -> "h:" + raw,
            sealer,
            new ActivationTokens(random),
            attempts,
            revoked,
            UUID::randomUUID,
            clock,
            new PasswordResetService.Settings(Duration.ofHours(1), Duration.ofMinutes(15)));
    id = register(EMAIL, "111");
    registration.activate(sent.getLast().token());
    sent.clear();
  }

  TransactionTemplate transactions(ShardId shard) {
    return new TransactionTemplate(
        new DataSourceTransactionManager(stores.shardSources.get(shard)));
  }

  TransactionOperations faultyCommits(ShardId shard) {
    return new TransactionOperations() {
      @Override
      public <T> T execute(TransactionCallback<T> action) {
        if (shardDown) {
          throw new IllegalStateException("synthetic shard outage");
        }
        T result =
            transactions(shard)
                .execute(
                    status -> {
                      T value = action.doInTransaction(status);
                      if (commitFault == CommitFault.ROLLED_BACK) {
                        status.setRollbackOnly();
                      }
                      return value;
                    });
        if (commitFault != CommitFault.NONE) {
          throw new TransactionSystemException("synthetic commit error");
        }
        return result;
      }
    };
  }

  UUID register(String email, String number) {
    return registration
        .register(new RegistrationForm(email, "+81", number, "JP", "1990-01-01", null, OLD, OLD))
        .customerId();
  }

  String requestLink() {
    resets.request(EMAIL);
    assertThat(registration.retryPendingMail(10)).isOne();
    return sent.getLast().token();
  }

  SignedIn signIn(String passwordHash) {
    return sessions.open(
        ShardId.A, new SessionIdentity(id, "CUSTOMER", EMAIL), passwordHash, clock.instant());
  }

  boolean accepted(SignedIn session) {
    return accessTokens
        .read(session.accessToken().value(), clock.instant())
        .filter(claims -> !revoked.anyRevoked(List.of(claims.sessionId(), claims.tokenId())))
        .isPresent();
  }

  String storedHash() {
    return stores.shards.get(ShardId.A).credentials(id).orElseThrow().passwordHash();
  }

  void lock() {
    for (int i = 0; i < 5; i++) {
      attempts.recordFailure(id, clock.instant());
    }
    assertThat(attempts.lockedFor(id, clock.instant())).isPresent();
  }

  void assertFailure(String token, Kind kind) {
    assertThatThrownBy(() -> resets.confirm(token, NEW, NEW))
        .isInstanceOfSatisfying(
            RegistrationFailure.class, failure -> assertThat(failure.kind()).isEqualTo(kind));
  }

  void assertConfirmFails(String token, boolean unchanged) {
    assertThatThrownBy(() -> resets.confirm(token, NEW, NEW))
        .isInstanceOfSatisfying(
            ConfirmFailure.class, failure -> assertThat(failure.unchanged()).isEqualTo(unchanged));
  }

  @Test
  void aCommitErrorIsReportedAsUnknownWhetherOrNotThePasswordChanged() {
    var session = signIn("h:" + OLD);
    lock();
    String token = requestLink();

    commitFault = CommitFault.ROLLED_BACK;
    assertConfirmFails(token, false);
    assertThat(storedHash()).isEqualTo("h:" + OLD);
    // Redis was written first and is not undone.
    assertThat(accepted(session)).isFalse();
    assertThat(attempts.lockedFor(id, clock.instant())).isEmpty();

    commitFault = CommitFault.ACKNOWLEDGEMENT_LOST;
    assertConfirmFails(token, false);
    assertThat(storedHash()).isEqualTo("h:" + NEW);

    commitFault = CommitFault.NONE;
    // A repeat that cannot reach the shard must not deny the change that was saved.
    shardDown = true;
    assertConfirmFails(token, false);
    shardDown = false;
    assertFailure(token, Kind.TOKEN_GONE);
  }

  @Test
  void theLinkChangesThePasswordClearsTheLockAndEndsEverySession() {
    var phone = signIn("h:" + OLD);
    var laptop = signIn("h:" + OLD);
    lock();

    String token = requestLink();
    assertThat(sent.getLast()).isEqualTo(new Sent(MailPurpose.PASSWORD_RESET, EMAIL, token));
    // Asking for a link changes nothing yet.
    assertThat(attempts.lockedFor(id, clock.instant())).isPresent();
    assertThat(accepted(phone)).isTrue();

    resets.confirm(token, NEW, NEW);

    assertThat(storedHash()).isEqualTo("h:" + NEW);
    assertThat(attempts.lockedFor(id, clock.instant())).isEmpty();
    for (SignedIn old : List.of(phone, laptop)) {
      assertThat(accepted(old)).isFalse();
      assertThatThrownBy(() -> sessions.refresh(old.refreshToken().value()))
          .isInstanceOf(SessionFailure.class);
    }
    assertThat(accepted(signIn("h:" + NEW))).isTrue();
  }

  @Test
  void aSignInThatVerifiedTheOldPasswordCannotOpenASessionAfterTheReset() {
    resets.confirm(requestLink(), NEW, NEW);
    assertThatThrownBy(() -> signIn("h:" + OLD))
        .isInstanceOfSatisfying(
            SessionFailure.class,
            failure -> assertThat(failure.kind()).isEqualTo(SessionFailure.Kind.UNAUTHENTICATED));
  }

  @Test
  void aLinkWorksOnceUntilItExpiresAndUsingItVoidsTheOthers() {
    String first = requestLink();
    String second = requestLink();
    resets.confirm(first, NEW, NEW);
    assertFailure(first, Kind.TOKEN_GONE);
    assertFailure(second, Kind.TOKEN_GONE);

    String third = requestLink();
    clock.advance(Duration.ofHours(1));
    assertFailure(third, Kind.TOKEN_GONE);
    assertFailure(new ActivationTokens(new SecureRandom()).issue(ShardId.B), Kind.TOKEN_GONE);
  }

  @Test
  void aNewRequestDoesNotBreakAnEarlierLinkOrQueueASecondMessage() {
    String first = requestLink();
    resets.request(EMAIL);
    resets.request("A@Example.com");
    assertThat(registration.retryPendingMail(10)).isOne();
    resets.confirm(first, NEW, NEW);
    assertThat(storedHash()).isEqualTo("h:" + NEW);
  }

  @Test
  void anExpiredUnsentMessageIsReplaced() {
    resets.request(EMAIL);
    clock.advance(Duration.ofHours(2));
    assertThat(registration.retryPendingMail(10)).isZero();
    resets.confirm(requestLink(), NEW, NEW);
    assertThat(storedHash()).isEqualTo("h:" + NEW);
  }

  @Test
  void unknownAndPendingAccountsGetNoMailAndTheSameAnswer() {
    register("pending@example.com", "222");
    sent.clear();
    resets.request("nobody@example.com");
    resets.request("pending@example.com");
    assertThat(registration.retryPendingMail(10)).isZero();
    assertThat(sent).isEmpty();
  }

  @Test
  void anActivationLinkCannotResetAPasswordNorAResetLinkActivate() {
    register("pending@example.com", "222");
    String activation = sent.getLast().token();
    assertFailure(activation, Kind.TOKEN_GONE);
    String reset = requestLink();
    assertThatThrownBy(() -> registration.activate(reset)).isInstanceOf(RegistrationFailure.class);
    registration.activate(activation);
    resets.confirm(reset, NEW, NEW);
  }

  @Test
  void aRedisOutageKeepsThePasswordAndTheLinkButCanAlreadyEndSessions() {
    var session = signIn("h:" + OLD);
    lock();
    String token = requestLink();

    revoked.failWrites = true;
    assertConfirmFails(token, true);
    assertThat(accepted(session)).isTrue();
    revoked.failWrites = false;
    attempts.down = true;
    assertConfirmFails(token, true);
    attempts.down = false;
    assertThat(storedHash()).isEqualTo("h:" + OLD);
    assertThat(accepted(session)).isFalse();
    assertThat(attempts.lockedFor(id, clock.instant())).isPresent();

    resets.confirm(token, NEW, NEW);
    assertThat(storedHash()).isEqualTo("h:" + NEW);
    assertThat(accepted(session)).isFalse();
  }

  @Test
  void outagesNeverRevealWhetherAnAccountExists() {
    String token = requestLink();
    shardDown = true;
    resets.request(EMAIL);
    resets.request("nobody@example.com");
    // The link was not checked, so nothing can be promised about it.
    assertConfirmFails(token, false);
    shardDown = false;
    directoryDown = true;
    for (String email : List.of(EMAIL, "nobody@example.com")) {
      assertThatThrownBy(() -> resets.request(email))
          .isInstanceOfSatisfying(
              RegistrationFailure.class,
              failure -> assertThat(failure.kind()).isEqualTo(Kind.UNAVAILABLE));
    }
  }

  @Test
  void invalidInputIsReportedByFieldAndKeepsTheLink() {
    String token = requestLink();
    assertThatThrownBy(() -> resets.confirm("not-a-token", "short", "other"))
        .isInstanceOfSatisfying(
            RegistrationPolicy.Invalid.class,
            invalid ->
                assertThat(invalid.issues())
                    .extracting(FieldIssue::field)
                    .containsExactly("token", "password", "repeatPassword"));
    assertThatThrownBy(() -> resets.confirm(token, "short", "short"))
        .isInstanceOf(RegistrationPolicy.Invalid.class);
    assertThatThrownBy(() -> resets.request("not-an-email"))
        .isInstanceOf(RegistrationPolicy.Invalid.class);
    resets.confirm(token, NEW, NEW);
  }

  @Test
  void lifetimesMustBePositive() {
    assertThatThrownBy(
            () -> new PasswordResetService.Settings(Duration.ZERO, Duration.ofMinutes(15)))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
