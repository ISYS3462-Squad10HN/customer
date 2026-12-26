package io.roomscanner.customer.identity.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.roomscanner.customer.identity.adapters.in.http.RegistrationController;
import io.roomscanner.customer.identity.adapters.out.jdbc.H2Stores;
import io.roomscanner.customer.identity.application.LocalSignInService;
import io.roomscanner.customer.identity.application.LocalSignInService.SignInRequest;
import io.roomscanner.customer.identity.application.SignInFailure;
import io.roomscanner.customer.identity.application.SsoFailure;
import io.roomscanner.customer.identity.config.IdentityRegistrationConfiguration.ActivationMailRelay;
import io.roomscanner.customer.identity.domain.RegistrationForm;
import io.roomscanner.customer.identity.domain.ShardId;
import java.net.URI;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.datasource.AbstractDataSource;
import org.springframework.web.util.UriComponentsBuilder;

class IdentityRegistrationConfigurationTest {
  static final String KEY = Base64.getEncoder().encodeToString(new byte[32]);

  static IdentityRegistrationProperties properties(String key) {
    return new IdentityRegistrationProperties(null, Map.of(), key, null, null, null, null);
  }

  static IdentityRegistrationProperties signInProperties(String accessKey) {
    return new IdentityRegistrationProperties(
        null,
        Map.of(),
        KEY,
        null,
        null,
        null,
        new IdentityRegistrationProperties.Session(accessKey, null, null, null));
  }

  @Test
  void ssoStaysUnavailableUntilAGoogleClientIsConfigured() {
    var stores = new H2Stores();
    var none = new IdentitySsoProperties(null);
    assertThat(none.google().configured()).isFalse();
    var unconfigured =
        IdentityRegistrationConfiguration.createSso(
            stores.directorySource,
            stores.shardSources,
            properties(KEY),
            none,
            new StringRedisTemplate(),
            (shard, identity, hash, now) -> {
              throw new AssertionError("no session without a provider");
            });
    assertThatThrownBy(() -> unconfigured.start("google", null))
        .isInstanceOfSatisfying(
            SsoFailure.class, ex -> assertThat(ex.kind()).isEqualTo(SsoFailure.Kind.UNAVAILABLE));

    var google =
        new IdentitySsoProperties.Google(
            "synthetic-client",
            "synthetic-secret",
            URI.create("https://portal.example/sign-in/complete"));
    assertThat(google.toString()).doesNotContain("synthetic-secret");
    var configured =
        IdentityRegistrationConfiguration.createSso(
            stores.directorySource,
            stores.shardSources,
            properties(KEY),
            new IdentitySsoProperties(google),
            new StringRedisTemplate(),
            (shard, identity, hash, now) -> {
              throw new AssertionError("not reached");
            });
    var started = configured.start("google", "/");
    assertThat(started.location().getHost()).isEqualTo("accounts.google.com");
    // A template with no connection cannot claim the attempt, so Google is never called.
    String state =
        UriComponentsBuilder.fromUri(started.location()).build().getQueryParams().getFirst("state");
    assertThatThrownBy(
            () -> configured.complete("google", "synthetic-code", state, started.stateCookie()))
        .isInstanceOfSatisfying(
            SsoFailure.class, ex -> assertThat(ex.kind()).isEqualTo(SsoFailure.Kind.UNAVAILABLE));
  }

  @Test
  void signInNeedsAnAccessKeyAndFailsClosedWithoutRedis() {
    var stores = new H2Stores();
    assertThat(properties(KEY).session().accessTtl()).hasMinutes(15);
    assertThat(properties(KEY).session().routeCacheTtl()).hasHours(24);
    assertThat(properties(KEY).session().refreshTtl()).hasDays(7);
    assertThat(signInProperties(KEY).session().toString()).doesNotContain(KEY);
    assertThatThrownBy(
            () ->
                IdentityRegistrationConfiguration.createSessions(
                    stores.directorySource,
                    stores.shardSources,
                    signInProperties(null),
                    new StringRedisTemplate()))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("access-key");

    var registration =
        IdentityRegistrationConfiguration.create(
            stores.directorySource, stores.shardSources, properties(KEY));
    registration.register(
        new RegistrationForm(
            "a@example.com",
            "+81",
            "312345678",
            "JP",
            "1990-01-01",
            null,
            "Synthetic1!",
            "Synthetic1!"));
    // A template with no connection: the route cache falls back, the lockout store fails closed.
    var signIn =
        IdentityRegistrationConfiguration.createSignIn(
            stores.directorySource,
            stores.shardSources,
            signInProperties(KEY),
            new StringRedisTemplate(),
            IdentityRegistrationConfiguration.createSessions(
                stores.directorySource,
                stores.shardSources,
                signInProperties(KEY),
                new StringRedisTemplate()));

    assertThatThrownBy(() -> signIn.signIn(SignInRequest.byEmail("a@example.com", "Synthetic1!")))
        .isInstanceOfSatisfying(
            SignInFailure.class,
            f -> assertThat(f.kind()).isEqualTo(SignInFailure.Kind.UNAVAILABLE));
    assertThatThrownBy(
            () -> signIn.signIn(SignInRequest.byEmail("nobody@example.com", "Synthetic1!")))
        .isInstanceOfSatisfying(
            SignInFailure.class, f -> assertThat(f.kind()).isEqualTo(SignInFailure.Kind.REJECTED));
  }

  /** Counts connection attempts, and refuses them while the shard is "down". */
  static final class SwitchableSource extends AbstractDataSource {
    final DataSource target;
    boolean down;
    int attempts;

    SwitchableSource(DataSource target) {
      this.target = target;
    }

    @Override
    public Connection getConnection() throws SQLException {
      attempts++;
      if (down) {
        throw new SQLException("synthetic shard outage");
      }
      return target.getConnection();
    }

    @Override
    public Connection getConnection(String username, String password) throws SQLException {
      return getConnection();
    }
  }

  @Test
  void aShardThatIsDownFailsFastWhileTheOtherShardIsStillRead() {
    var stores = new H2Stores();
    var registration =
        IdentityRegistrationConfiguration.create(
            stores.directorySource, stores.shardSources, properties(KEY));
    for (String country : List.of("JP", "KR")) {
      registration.register(
          new RegistrationForm(
              country + "@example.com",
              "+81",
              country.equals("JP") ? "111" : "222",
              country,
              "1990-01-01",
              null,
              "Synthetic1!",
              "Synthetic1!"));
    }
    var japan = new SwitchableSource(stores.shardSources.get(ShardId.A));
    var korea = new SwitchableSource(stores.shardSources.get(ShardId.B));
    Map<ShardId, DataSource> sources = Map.of(ShardId.A, japan, ShardId.B, korea);
    var redis = new StringRedisTemplate();
    var signIn =
        IdentityRegistrationConfiguration.createSignIn(
            stores.directorySource,
            sources,
            signInProperties(KEY),
            redis,
            IdentityRegistrationConfiguration.createSessions(
                stores.directorySource, sources, signInProperties(KEY), redis));

    japan.down = true;
    for (int i = 0; i < 6; i++) {
      assertKind(signIn, "jp@example.com", SignInFailure.Kind.UNAVAILABLE);
    }
    assertThat(japan.attempts).isEqualTo(3);

    // The other shard and the directory still answer. Redis is absent, so sign-in stops after it.
    assertKind(signIn, "kr@example.com", SignInFailure.Kind.UNAVAILABLE);
    assertThat(korea.attempts).isEqualTo(1);
    assertKind(signIn, "nobody@example.com", SignInFailure.Kind.REJECTED);
  }

  private static void assertKind(
      LocalSignInService signIn, String email, SignInFailure.Kind expected) {
    assertThatThrownBy(() -> signIn.signIn(SignInRequest.byEmail(email, "Synthetic1!")))
        .isInstanceOfSatisfying(SignInFailure.class, f -> assertThat(f.kind()).isEqualTo(expected));
  }

  @Test
  void passwordResetQueuesAnEncryptedLinkForAnActiveAccount() {
    var stores = new H2Stores();
    IdentityRegistrationConfiguration.create(
            stores.directorySource, stores.shardSources, properties(KEY))
        .register(
            new RegistrationForm(
                "a@example.com",
                "+81",
                "312345678",
                "JP",
                "1990-01-01",
                null,
                "Synthetic1!",
                "Synthetic1!"));
    var sql = stores.shardSql(ShardId.A);
    sql.sql("UPDATE customer_account SET status = 'ACTIVE'").update();

    IdentityRegistrationConfiguration.createPasswordResets(
            stores.directorySource,
            stores.shardSources,
            signInProperties(KEY),
            new StringRedisTemplate())
        .request("A@example.com");

    assertThat(
            sql.sql(
                    """
                    SELECT COUNT(*) FROM outbox o
                    JOIN one_time_token t ON t.token_hash = o.token_hash
                    WHERE t.purpose = 'PASSWORD_RESET' AND o.sealed_token IS NOT NULL
                    """)
                .query(Integer.class)
                .single())
        .isEqualTo(1);
  }

  @Test
  void wiresTheOwnedStoresWithArgon2AndKeepsMailPendingUntilAProviderIsConfigured() {
    var stores = new H2Stores();
    var service =
        IdentityRegistrationConfiguration.create(
            stores.directorySource, stores.shardSources, properties(KEY));

    var registered =
        service.register(
            new RegistrationForm(
                "a@example.com",
                "+81",
                "312345678",
                "JP",
                "1990-01-01",
                null,
                "Synthetic1!",
                "Synthetic1!"));

    assertThat(registered.activationEmailSent()).isFalse();
    assertThat(
            stores
                .shardSql(ShardId.A)
                .sql("SELECT password_hash FROM customer_account")
                .query(String.class)
                .single())
        .startsWith("$argon2id$");
  }

  @Test
  void defaultsAndRequiredSettings() {
    var defaults = properties(KEY);
    assertThat(defaults.activationTtl()).hasHours(24);
    assertThat(defaults.staleReservation()).hasMinutes(10);
    assertThat(defaults.toString()).doesNotContain(KEY);

    var stores = new H2Stores();
    assertThatThrownBy(
            () ->
                IdentityRegistrationConfiguration.create(
                    stores.directorySource, stores.shardSources, properties(" ")))
        .isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(() -> new IdentityRegistrationConfiguration.IdentityDatabases(defaults))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("directory");
  }

  static ApplicationContextRunner runner() {
    return new ApplicationContextRunner()
        .withUserConfiguration(
            IdentityRegistrationConfiguration.class, RegistrationController.class);
  }

  @Test
  void registrationIsOffByDefault() {
    runner()
        .run(
            context -> {
              assertThat(context).hasNotFailed();
              assertThat(context).doesNotHaveBean(RegistrationController.class);
            });
  }

  @Test
  void theEnabledServiceStartsAndTheRelaySurvivesUnavailableShards() {
    // These databases have no schema, so each shard read fails and must be contained.
    runner()
        .withPropertyValues(
            "roomscanner.identity.registration.enabled=true",
            "roomscanner.identity.sealing-key=" + KEY,
            "roomscanner.identity.directory.url=jdbc:h2:mem:wiring-directory",
            "roomscanner.identity.shards.a.url=jdbc:h2:mem:wiring-a",
            "roomscanner.identity.shards.b.url=jdbc:h2:mem:wiring-b")
        .run(
            context -> {
              assertThat(context).hasNotFailed();
              assertThat(context).hasSingleBean(RegistrationController.class);
              assertThatCode(context.getBean(ActivationMailRelay.class)::retry)
                  .doesNotThrowAnyException();
            });
  }
}
