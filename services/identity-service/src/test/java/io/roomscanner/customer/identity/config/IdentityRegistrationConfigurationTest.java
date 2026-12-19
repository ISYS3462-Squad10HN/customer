package io.roomscanner.customer.identity.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.roomscanner.customer.identity.adapters.in.http.RegistrationController;
import io.roomscanner.customer.identity.adapters.out.jdbc.H2Stores;
import io.roomscanner.customer.identity.application.LocalSignInService.SignInRequest;
import io.roomscanner.customer.identity.application.SignInFailure;
import io.roomscanner.customer.identity.config.IdentityRegistrationConfiguration.ActivationMailRelay;
import io.roomscanner.customer.identity.domain.RegistrationForm;
import io.roomscanner.customer.identity.domain.ShardId;
import java.util.Base64;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.data.redis.core.StringRedisTemplate;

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
