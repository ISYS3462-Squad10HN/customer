package io.roomscanner.customer.identity.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.roomscanner.customer.identity.adapters.out.crypto.AesGcmSecretSealer;
import io.roomscanner.customer.identity.adapters.out.jdbc.H2Stores;
import io.roomscanner.customer.identity.adapters.out.jdbc.JdbcRefreshSessions;
import io.roomscanner.customer.identity.adapters.out.token.JweAccessTokens;
import io.roomscanner.customer.identity.application.LocalRegistrationServiceTest.MutableClock;
import io.roomscanner.customer.identity.application.LocalSignInService.SignedIn;
import io.roomscanner.customer.identity.application.ProfilePorts.StoredProfile;
import io.roomscanner.customer.identity.application.RegistrationPorts.Identifier;
import io.roomscanner.customer.identity.application.SessionServiceTest.MapRevokedIds;
import io.roomscanner.customer.identity.application.SsoPorts.IdentityProvider;
import io.roomscanner.customer.identity.application.SsoPorts.Provider;
import io.roomscanner.customer.identity.application.SsoPorts.ProviderIdentity;
import io.roomscanner.customer.identity.application.SsoService.Authenticated;
import io.roomscanner.customer.identity.application.SsoService.Registration;
import io.roomscanner.customer.identity.application.SsoService.RegistrationRequired;
import io.roomscanner.customer.identity.application.SsoService.Started;
import io.roomscanner.customer.identity.domain.FieldIssue;
import io.roomscanner.customer.identity.domain.RegistrationForm;
import io.roomscanner.customer.identity.domain.RegistrationPolicy;
import io.roomscanner.customer.identity.domain.ShardId;
import java.net.URI;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * SSO registration and sign-in (#20) on the owned H2 stores with the real session service and
 * access tokens. The provider is a scripted stand-in; its own checks are in
 * GoogleIdentityProviderTest.
 */
class SsoServiceTest {
  static final Instant START = Instant.parse("2026-12-22T03:00:00Z");
  static final ProviderIdentity MINH =
      new ProviderIdentity(
          "https://accounts.google.com", "1098765432101", "Minh_Nguyen@example.com", "Minh Nguyen");

  H2Stores stores;
  MutableClock clock;
  MapRevokedIds revoked;
  JweAccessTokens tokens;
  SessionService sessions;
  ScriptedGoogle google;
  SsoService sso;
  Map<String, Duration> used;
  boolean directoryDown;
  boolean claimsDown;

  @BeforeEach
  void setUp() {
    stores = new H2Stores();
    clock = new MutableClock(START);
    revoked = new MapRevokedIds();
    var random = new SecureRandom();
    tokens = new JweAccessTokens(new byte[32], Duration.ofMinutes(15), random);
    Map<ShardId, JdbcRefreshSessions> refresh = new EnumMap<>(ShardId.class);
    stores.shardSources.forEach(
        (id, source) ->
            refresh.put(
                id,
                new JdbcRefreshSessions(
                    JdbcClient.create(source),
                    new TransactionTemplate(new DataSourceTransactionManager(source)))));
    sessions =
        new SessionService(
            stores.directory::shardOf,
            refresh::get,
            revoked,
            tokens,
            random,
            UUID::randomUUID,
            clock,
            new SessionService.Settings(
                Duration.ofMinutes(15), Duration.ofDays(7), Duration.ofSeconds(10)));
    google = new ScriptedGoogle();
    used = new ConcurrentHashMap<>();
    sso = service(List.of(google));
  }

  SsoService service(List<IdentityProvider> providers) {
    return service(providers, stores.shards::get, sessions);
  }

  SsoService service(
      List<IdentityProvider> providers,
      SsoPorts.SsoAccountShards shards,
      SessionPorts.SessionOpener opener) {
    var directory = stores.directory;
    return new SsoService(
        providers,
        new SsoPorts.SsoDirectory() {
          @Override
          public java.util.Optional<RegistrationPorts.Conflict> reserve(
              UUID customerId, ShardId shard, Map<Identifier, String> keys, Instant now) {
            down();
            return directory.reserve(customerId, shard, keys, now);
          }

          @Override
          public void commit(UUID customerId) {
            directory.commit(customerId);
          }

          @Override
          public boolean release(UUID customerId) {
            return directory.release(customerId);
          }

          @Override
          public java.util.Optional<SignInPorts.Route> find(Identifier type, String key) {
            down();
            return directory.find(type, key);
          }

          private void down() {
            if (directoryDown) {
              throw new IllegalStateException("synthetic directory outage");
            }
          }
        },
        shards,
        opener,
        (state, lifetime) -> {
          if (claimsDown) {
            throw new IllegalStateException("synthetic claim store outage");
          }
          return used.putIfAbsent(state, lifetime) == null;
        },
        new AesGcmSecretSealer(new byte[32], new SecureRandom()),
        new SecureRandom(),
        UUID::randomUUID,
        clock,
        SsoService.Settings.CONTRACT);
  }

  /** Runs the browser part: start, then return from the provider with the same state. */
  SsoService.Completion signInWithGoogle() {
    Started started = sso.start("google", "/trips");
    return sso.complete("google", "synthetic-code", google.state, started.stateCookie());
  }

  Registration form(String token) {
    return new Registration(token, "+84", "912345678", "VN", "1998-04-12", null);
  }

  SignedIn registerMinh() {
    var required = (RegistrationRequired) signInWithGoogle();
    return sso.register(form(required.registrationToken()));
  }

  @Test
  void aNewIdentityFillsTheMissingFieldsAndGetsAnActivePasswordlessAccount() {
    var completion = signInWithGoogle();

    assertThat(completion).isInstanceOf(RegistrationRequired.class);
    var required = (RegistrationRequired) completion;
    assertThat(required.missingFields()).containsExactly("phone", "countryOfResidence", "birthday");
    SignedIn session = sso.register(form(required.registrationToken()));

    UUID id = session.identity().customerId();
    assertThat(session.identity().email()).isEqualTo("minh_nguyen@example.com");
    assertThat(stores.directory.find(Identifier.SSO, MINH.directoryKey()))
        .hasValueSatisfying(route -> assertThat(route.shard()).isEqualTo(ShardId.A));
    var row =
        stores
            .shardSql(ShardId.A)
            .sql(
                "SELECT auth_method, status, password_hash FROM customer_account"
                    + " WHERE customer_id = :id")
            .param("id", id)
            .query()
            .singleRow();
    assertThat(row.get("AUTH_METHOD")).isEqualTo("GOOGLE");
    assertThat(row.get("STATUS")).isEqualTo("ACTIVE");
    assertThat(row.get("PASSWORD_HASH")).isNull();
    // CP-REG-U03: no activation email for an SSO account.
    assertThat(
            stores
                .shardSql(ShardId.A)
                .sql("SELECT COUNT(*) FROM outbox WHERE customer_id = :id")
                .param("id", id)
                .query(Integer.class)
                .single())
        .isZero();
  }

  @Test
  void theAccessTokenCarriesTheProviderIdentityAppIdAndRole() {
    SignedIn session = registerMinh();

    Map<String, Object> claims =
        tokens.open(session.accessToken().value(), clock.instant()).orElseThrow();
    assertThat(claims)
        .containsEntry("sub", session.identity().customerId().toString())
        .containsEntry("role", "CUSTOMER")
        .containsEntry("amr", "sso");
    assertThat(claims.get("idp"))
        .isEqualTo(
            Map.of(
                "iss", "https://accounts.google.com",
                "sub", "1098765432101",
                "email", "minh_nguyen@example.com",
                "name", "Minh Nguyen"));
  }

  @Test
  void aReturningIdentitySignsInToTheSameAccountAndRefreshKeepsItsIdentity() {
    UUID id = registerMinh().identity().customerId();

    var completion = signInWithGoogle();

    assertThat(completion).isInstanceOf(Authenticated.class);
    SignedIn session = ((Authenticated) completion).session();
    assertThat(session.identity().customerId()).isEqualTo(id);
    SignedIn refreshed = sessions.refresh(session.refreshToken().value());
    assertThat(tokens.open(refreshed.accessToken().value(), clock.instant()).orElseThrow())
        .containsEntry("amr", "sso")
        .containsKey("idp");
    sessions.signOut(refreshed.accessToken().value());
    var claims = tokens.read(refreshed.accessToken().value(), clock.instant()).orElseThrow();
    assertThat(revoked.anyRevoked(List.of(claims.sessionId(), claims.tokenId()))).isTrue();
  }

  /** The customer has moved to a country that belongs to the other shard (#97). */
  void moveToKorea(UUID id) {
    var stored = stores.profiles.get(ShardId.A).find(id).orElseThrow();
    var edited =
        new StoredProfile(
            id,
            stored.email(),
            stored.authMethod(),
            stored.phone(),
            "KR",
            stored.birthday(),
            stored.passportNumberSealed(),
            stored.version(),
            stored.moving());
    assertThat(stores.moves(clock).move(ShardId.A, ShardId.B, edited)).isTrue();
    assertThat(stores.directory.shardOf(id)).contains(ShardId.B);
  }

  @Test
  void anAccountInItsNewShardKeepsItsGoogleSignInAndItsSessions() {
    SignedIn before = registerMinh();
    UUID id = before.identity().customerId();

    moveToKorea(id);

    var completion = (Authenticated) signInWithGoogle();
    assertThat(completion.session().identity().customerId()).isEqualTo(id);
    SignedIn refreshed = sessions.refresh(before.refreshToken().value());
    assertThat(tokens.open(refreshed.accessToken().value(), clock.instant()).orElseThrow())
        .containsEntry("amr", "sso")
        .containsKey("idp");
  }

  /** Otherwise the customer would be asked to register again. */
  @Test
  void aSignInFollowsAnAccountThatLeavesAfterItsRouteWasRead() {
    UUID id = registerMinh().identity().customerId();
    var here = new AtomicBoolean(true);
    sso =
        service(
            List.of(google),
            shard -> {
              if (here.getAndSet(false)) {
                moveToKorea(id);
              }
              return stores.shards.get(shard);
            },
            sessions);

    var completion = signInWithGoogle();

    assertThat(completion).isInstanceOf(Authenticated.class);
    assertThat(((Authenticated) completion).session().identity().customerId()).isEqualTo(id);
  }

  @Test
  void theFlowUsesPkceS256AndTheNonceFromItsOwnStart() {
    signInWithGoogle();

    assertThat(google.challenge).isEqualTo(SsoService.challenge(google.verifier));
    assertThat(google.verifier).hasSizeGreaterThanOrEqualTo(43);
    assertThat(google.exchangedNonce).isEqualTo(google.nonce);
  }

  @Test
  void onlyTheBrowserThatStartedCanFinishBeforeTheStateExpires() {
    Started started = sso.start("google", null);
    String state = google.state;
    Started other = sso.start("google", null);

    expect(() -> sso.complete("google", "code", state, null), SsoFailure.Kind.INVALID_STATE);
    expect(() -> sso.complete("google", "code", "forged", started.stateCookie()), invalidState());
    expect(() -> sso.complete("google", "code", state, other.stateCookie()), invalidState());
    expect(() -> sso.complete("google", "code", state, "not-sealed"), invalidState());
    String tampered =
        started.stateCookie().substring(0, 20)
            + (started.stateCookie().charAt(20) == 'A' ? 'B' : 'A')
            + started.stateCookie().substring(21);
    expect(() -> sso.complete("google", "code", state, tampered), invalidState());
    clock.advance(Duration.ofMinutes(10));
    expect(() -> sso.complete("google", "code", state, started.stateCookie()), invalidState());
    assertThat(google.exchanges).isZero();
    // A guess with the wrong state or cookie does not use up the real attempt.
    assertThat(used).isEmpty();
  }

  @Test
  void anAttemptWorksOnceEvenWithACopyOfItsCookie() {
    Started started = sso.start("google", "/trips");
    String state = google.state;

    assertThat(sso.complete("google", "code", state, started.stateCookie()))
        .isInstanceOf(RegistrationRequired.class);

    expect(() -> sso.complete("google", "code", state, started.stateCookie()), invalidState());
    // Another instance shares only the claims.
    var replica = service(List.of(google));
    expect(() -> replica.complete("google", "code", state, started.stateCookie()), invalidState());
    assertThat(google.exchanges).isEqualTo(1);
    // The claim outlives the ten-minute cookie, so the attempt cannot open again.
    assertThat(used).containsExactly(Map.entry(state, Duration.ofMinutes(11)));
  }

  @Test
  void onlyOneOfTwoConcurrentCallbacksReachesTheProvider() throws Exception {
    Started started = sso.start("google", "/trips");
    String state = google.state;
    var replica = service(List.of(google));
    var redeeming = new CountDownLatch(1);
    var answer = new CountDownLatch(1);
    google.beforeAnswer =
        () -> {
          redeeming.countDown();
          assertThat(answer.await(10, TimeUnit.SECONDS)).isTrue();
          return null;
        };

    try (var pool = Executors.newSingleThreadExecutor()) {
      var first = pool.submit(() -> sso.complete("google", "code", state, started.stateCookie()));
      assertThat(redeeming.await(10, TimeUnit.SECONDS)).isTrue();
      expect(
          () -> replica.complete("google", "code", state, started.stateCookie()), invalidState());
      answer.countDown();
      assertThat(first.get(10, TimeUnit.SECONDS)).isInstanceOf(RegistrationRequired.class);
    }
    assertThat(google.exchanges).isEqualTo(1);
  }

  @Test
  void aRefusedCodeUsesUpTheAttemptAndAnUnstoredClaimFailsClosed() {
    Started refused = sso.start("google", null);
    String state = google.state;
    google.failure = new SsoFailure(SsoFailure.Kind.DENIED);
    expect(() -> sso.complete("google", "code", state, refused.stateCookie()), denied());
    google.failure = null;
    expect(() -> sso.complete("google", "code", state, refused.stateCookie()), invalidState());
    assertThat(google.exchanges).isEqualTo(1);

    claimsDown = true;
    expect(this::signInWithGoogle, SsoFailure.Kind.UNAVAILABLE);
    assertThat(google.exchanges).isEqualTo(1);
  }

  @Test
  void unsupportedProvidersUnsafeReturnsAndAMissingConfigurationAreRefused() {
    expect(() -> sso.start("facebook", null), SsoFailure.Kind.UNSUPPORTED_PROVIDER);
    for (String unsafe :
        List.of("//evil.example", "/\\evil.example", "https://evil.example", "/a\nb", "", "a")) {
      expect(() -> sso.start("google", unsafe), SsoFailure.Kind.UNSAFE_RETURN);
    }
    assertThat(sso.start("google", "/rooms/1?date=2026-12-30").location()).isNotNull();
    expect(() -> service(List.of()).start("google", null), SsoFailure.Kind.UNAVAILABLE);
  }

  @Test
  void aRegistrationTokenIsSealedSingleUseAndExpires() {
    var required = (RegistrationRequired) signInWithGoogle();
    String token = required.registrationToken();

    expect(() -> sso.register(form(token.substring(1))), SsoFailure.Kind.INVALID_REGISTRATION);
    expect(() -> sso.register(form(null)), SsoFailure.Kind.INVALID_REGISTRATION);
    sso.register(form(token));
    // The provider identity now has an account, so the same token cannot make a second one.
    expect(
        () -> sso.register(new Registration(token, "+84", "912345679", "VN", "1998-04-12", null)),
        SsoFailure.Kind.ALREADY_REGISTERED);

    google.identity = new ProviderIdentity(MINH.issuer(), "other-subject", "b@example.com", null);
    var late = (RegistrationRequired) signInWithGoogle();
    clock.advance(Duration.ofMinutes(10));
    expect(() -> sso.register(form(late.registrationToken())), invalidRegistration());
  }

  @Test
  void anExistingEmailOrPhoneIsAConflictAndNeverLinked() {
    // The email is taken after the callback answered, so the registration has to find out.
    var required = (RegistrationRequired) signInWithGoogle();
    UUID local = registerLocal("minh_nguyen@example.com", "+84", "900000001");
    assertThatThrownBy(() -> sso.register(form(required.registrationToken())))
        .isInstanceOfSatisfying(
            RegistrationFailure.class,
            ex -> assertThat(ex.kind()).isEqualTo(RegistrationFailure.Kind.EMAIL_TAKEN));
    assertThat(stores.directory.find(Identifier.SSO, MINH.directoryKey())).isEmpty();
    assertThat(stores.shards.get(ShardId.A).credentials(local)).isPresent();

    google.identity = new ProviderIdentity(MINH.issuer(), "2", "new@example.com", null);
    registerLocal("someone@example.com", "+84", "912345678");
    var second = (RegistrationRequired) signInWithGoogle();
    assertThatThrownBy(() -> sso.register(form(second.registrationToken())))
        .isInstanceOfSatisfying(
            RegistrationFailure.class,
            ex -> assertThat(ex.kind()).isEqualTo(RegistrationFailure.Kind.PHONE_TAKEN));
  }

  @Test
  void aCallbackRefusesAnEmailThatAPasswordAccountHas() {
    UUID local = registerLocal("minh_nguyen@example.com", "+84", "900000001");
    // Google may write the same address differently.
    google.identity = new ProviderIdentity(MINH.issuer(), "2", "Minh_Nguyen@Example.com", null);

    expect(this::signInWithGoogle, SsoFailure.Kind.EMAIL_TAKEN);
    assertThat(stores.directory.find(Identifier.SSO, google.identity.directoryKey())).isEmpty();
    assertThat(stores.shards.get(ShardId.A).credentials(local)).isPresent();
    assertThat(sessionCount()).isZero();
    // The attempt is used up like any other.
    assertThat(used).hasSize(1);
  }

  @Test
  void aCallbackRefusesAnEmailThatAnotherGoogleAccountHas() {
    UUID first = registerMinh().identity().customerId();
    long before = sessionCount();
    google.identity = new ProviderIdentity(MINH.issuer(), "2", MINH.email(), null);

    expect(this::signInWithGoogle, SsoFailure.Kind.EMAIL_TAKEN);
    assertThat(sessionCount()).isEqualTo(before);

    google.identity = MINH;
    assertThat(((Authenticated) signInWithGoogle()).session().identity().customerId())
        .isEqualTo(first);
  }

  @Test
  void aReturningCustomerKeepsTheirAccountWhenTheirNewEmailIsTaken() {
    UUID minh = registerMinh().identity().customerId();
    registerLocal("someone@example.com", "+84", "900000002");
    google.identity =
        new ProviderIdentity(MINH.issuer(), MINH.subject(), "someone@example.com", null);

    assertThat(((Authenticated) signInWithGoogle()).session().identity().customerId())
        .isEqualTo(minh);
  }

  @Test
  void aSignUpThatWasLeftHalfwayCanStillBeFinished() {
    Map<Identifier, String> keys = new java.util.LinkedHashMap<>();
    keys.put(Identifier.SSO, MINH.directoryKey());
    keys.put(Identifier.EMAIL, "minh_nguyen@example.com");
    keys.put(Identifier.PHONE, "+84912345678");
    stores.directory.reserve(UUID.randomUUID(), ShardId.A, keys, clock.instant());
    assertThat(signInWithGoogle()).isInstanceOf(RegistrationRequired.class);

    // Another customer's claim on the email does not count either until it has an account.
    google.identity = new ProviderIdentity(MINH.issuer(), "2", MINH.email(), null);
    clock.advance(Duration.ofMinutes(11));
    var required = (RegistrationRequired) signInWithGoogle();
    assertThat(sso.register(form(required.registrationToken())).identity().email())
        .isEqualTo("minh_nguyen@example.com");
  }

  @Test
  void aCallbackFailsClosedWhenTheAccountOfTheEmailCannotBeRead() {
    registerLocal("minh_nguyen@example.com", "+84", "900000001");
    sso =
        service(
            List.of(google),
            shard -> {
              throw new IllegalStateException("synthetic shard outage");
            },
            sessions);
    expect(this::signInWithGoogle, SsoFailure.Kind.UNAVAILABLE);
  }

  private long sessionCount() {
    return stores.shardSources.keySet().stream()
        .mapToLong(
            shard ->
                stores
                    .shardSql(shard)
                    .sql("SELECT COUNT(*) FROM refresh_session")
                    .query(Long.class)
                    .single())
        .sum();
  }

  @Test
  void anSsoAccountHasNoPasswordLoginAndNoResetLink() {
    UUID id = registerMinh().identity().customerId();

    // Local sign-in reads credentials only for LOCAL accounts, so this account looks unknown.
    assertThat(stores.shards.get(ShardId.A).credentials(id)).isEmpty();
    // A session needs the account's password hash, and an SSO account has none to match.
    assertThatThrownBy(
            () ->
                sessions.open(
                    ShardId.A,
                    new SignInPorts.SessionIdentity(id, "CUSTOMER", "minh_nguyen@example.com"),
                    "h:Synthetic1!",
                    clock.instant()))
        .isInstanceOf(SessionFailure.class);
  }

  @Test
  void invalidFieldsAreReportedTogether() {
    var required = (RegistrationRequired) signInWithGoogle();

    assertThatThrownBy(
            () ->
                sso.register(
                    new Registration(
                        required.registrationToken(), "84", "x", "XX", "2999-01-01", " ")))
        .isInstanceOfSatisfying(
            RegistrationPolicy.Invalid.class,
            ex ->
                assertThat(ex.issues())
                    .extracting(FieldIssue::field)
                    .containsExactly(
                        "phone.dialCode",
                        "phone.number",
                        "countryOfResidence",
                        "birthday",
                        "passportNumber"));
  }

  @Test
  void providerRefusalsAndStoreOutagesAreReportedAsSuch() {
    google.failure = new SsoFailure(SsoFailure.Kind.DENIED);
    expect(this::signInWithGoogle, SsoFailure.Kind.DENIED);
    google.failure = null;

    directoryDown = true;
    expect(this::signInWithGoogle, SsoFailure.Kind.UNAVAILABLE);
  }

  @Test
  void anAbandonedReservationOfThePhoneIsRecoveredOnceItIsStale() {
    Map<Identifier, String> keys = new java.util.LinkedHashMap<>();
    keys.put(Identifier.EMAIL, "left@example.com");
    keys.put(Identifier.PHONE, "+84912345678");
    UUID abandoned = UUID.randomUUID();
    stores.directory.reserve(abandoned, ShardId.A, keys, clock.instant());
    var required = (RegistrationRequired) signInWithGoogle();
    assertThatThrownBy(() -> sso.register(form(required.registrationToken())))
        .isInstanceOf(RegistrationFailure.class);

    clock.advance(Duration.ofMinutes(11));
    var fresh = (RegistrationRequired) signInWithGoogle();
    SignedIn session = sso.register(form(fresh.registrationToken()));

    assertThat(session.identity().customerId()).isNotEqualTo(abandoned);
    assertThat(stores.directory.shardOf(abandoned)).isEmpty();
  }

  @Test
  void aShardWriteWithAnUnknownOutcomeIsSettledByTheFence() {
    var real = stores.shards.get(ShardId.A);
    boolean[] commitThenFail = {false};
    SsoPorts.SsoAccounts flaky =
        new SsoPorts.SsoAccounts() {
          @Override
          public void createActive(SsoPorts.NewSsoAccount account) {
            if (commitThenFail[0]) {
              real.createActive(account);
            }
            throw new IllegalStateException("synthetic lost acknowledgement");
          }

          @Override
          public RegistrationPorts.Fate settle(UUID customerId, Instant now) {
            return real.settle(customerId, now);
          }

          @Override
          public boolean exists(UUID customerId) {
            return real.exists(customerId);
          }

          @Override
          public java.util.Optional<SsoPorts.SsoAccount> ssoAccount(
              UUID customerId, String issuer, String subject) {
            return real.ssoAccount(customerId, issuer, subject);
          }
        };
    sso = service(List.of(google), shard -> flaky, sessions);

    var first = (RegistrationRequired) signInWithGoogle();
    assertThatThrownBy(() -> sso.register(form(first.registrationToken())))
        .isInstanceOfSatisfying(
            RegistrationFailure.class,
            ex -> assertThat(ex.kind()).isEqualTo(RegistrationFailure.Kind.UNAVAILABLE));
    // ABANDONED won, so the identifiers were released at once.
    assertThat(stores.directory.find(Identifier.SSO, MINH.directoryKey())).isEmpty();

    commitThenFail[0] = true;
    var second = (RegistrationRequired) signInWithGoogle();
    SignedIn session = sso.register(form(second.registrationToken()));
    assertThat(stores.directory.find(Identifier.SSO, MINH.directoryKey()))
        .hasValueSatisfying(
            route -> assertThat(route.customerId()).isEqualTo(session.identity().customerId()));
  }

  @Test
  void sessionAndDirectoryFailuresAfterTheProviderAreUnavailable() {
    var required = (RegistrationRequired) signInWithGoogle();
    directoryDown = true;
    assertThatThrownBy(() -> sso.register(form(required.registrationToken())))
        .isInstanceOfSatisfying(
            RegistrationFailure.class,
            ex -> assertThat(ex.kind()).isEqualTo(RegistrationFailure.Kind.UNAVAILABLE));
    directoryDown = false;

    sso =
        service(
            List.of(google),
            stores.shards::get,
            (shard, identity, hash, now) -> {
              throw new SessionFailure(SessionFailure.Kind.UNAVAILABLE, null);
            });
    var again = (RegistrationRequired) signInWithGoogle();
    expect(() -> sso.register(form(again.registrationToken())), SsoFailure.Kind.UNAVAILABLE);
    // The account exists now, so the next sign-in finds it and only the session failed.
    expect(this::signInWithGoogle, SsoFailure.Kind.UNAVAILABLE);
    sso =
        service(
            List.of(google),
            stores.shards::get,
            (shard, identity, hash, now) -> {
              throw new SessionFailure(SessionFailure.Kind.UNAUTHENTICATED, null);
            });
    expect(this::signInWithGoogle, SsoFailure.Kind.DENIED);
    sso =
        service(
            List.of(google),
            stores.shards::get,
            (shard, identity, hash, now) -> {
              throw new IllegalStateException("synthetic");
            });
    expect(this::signInWithGoogle, SsoFailure.Kind.UNAVAILABLE);
  }

  @Test
  void aMissingCodeIsRefusedAndNothingPrivateIsPrinted() {
    Started started = sso.start("google", null);
    expect(() -> sso.complete("google", " ", google.state, started.stateCookie()), denied());
    assertThat(started.toString()).doesNotContain(started.stateCookie());
    var required = new RegistrationRequired("sealed", SsoService.MISSING_FIELDS);
    assertThat(required.toString()).doesNotContain("sealed");
    assertThat(form("sealed").toString()).doesNotContain("sealed").doesNotContain("912345678");
    assertThat(MINH.toString()).doesNotContain(MINH.email());
  }

  static SsoFailure.Kind denied() {
    return SsoFailure.Kind.DENIED;
  }

  UUID registerLocal(String email, String dialCode, String number) {
    List<String> links = new ArrayList<>();
    var random = new SecureRandom();
    var registration =
        new LocalRegistrationService(
            stores.directory,
            stores.shards::get,
            raw -> "h:" + raw,
            new AesGcmSecretSealer(new byte[32], random),
            (purpose, recipient, token) -> links.add(token),
            new ActivationTokens(random),
            UUID::randomUUID,
            clock,
            new LocalRegistrationService.Settings(Duration.ofHours(24), Duration.ofMinutes(10)));
    UUID id =
        registration
            .register(
                new RegistrationForm(
                    email,
                    dialCode,
                    number,
                    "VN",
                    "1990-01-01",
                    null,
                    "Synthetic1!",
                    "Synthetic1!"))
            .customerId();
    registration.activate(links.getLast());
    return id;
  }

  static SsoFailure.Kind invalidState() {
    return SsoFailure.Kind.INVALID_STATE;
  }

  static SsoFailure.Kind invalidRegistration() {
    return SsoFailure.Kind.INVALID_REGISTRATION;
  }

  static void expect(Runnable call, SsoFailure.Kind kind) {
    assertThatThrownBy(call::run)
        .isInstanceOfSatisfying(SsoFailure.class, ex -> assertThat(ex.kind()).isEqualTo(kind));
  }

  /** Records what the service sent and answers with a scripted identity. */
  static final class ScriptedGoogle implements IdentityProvider {
    ProviderIdentity identity = MINH;
    SsoFailure failure;
    String state;
    String nonce;
    String challenge;
    String verifier;
    String exchangedNonce;
    int exchanges;
    Callable<Void> beforeAnswer = () -> null;

    @Override
    public Provider provider() {
      return Provider.GOOGLE;
    }

    @Override
    public URI authorizationUrl(String state, String nonce, String codeChallenge) {
      this.state = state;
      this.nonce = nonce;
      this.challenge = codeChallenge;
      return URI.create("https://accounts.example/auth?state=" + state);
    }

    @Override
    public ProviderIdentity exchange(String code, String codeVerifier, String nonce) {
      exchanges++;
      this.verifier = codeVerifier;
      this.exchangedNonce = nonce;
      try {
        beforeAnswer.call();
      } catch (Exception ex) {
        throw new AssertionError(ex);
      }
      if (failure != null) {
        throw failure;
      }
      return identity;
    }
  }
}
