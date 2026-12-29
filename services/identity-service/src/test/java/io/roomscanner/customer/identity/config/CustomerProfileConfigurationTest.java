package io.roomscanner.customer.identity.config;

import static io.roomscanner.customer.identity.config.IdentityRegistrationConfigurationTest.KEY;
import static io.roomscanner.customer.identity.config.IdentityRegistrationConfigurationTest.properties;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.awaitility.Awaitility.await;

import io.roomscanner.customer.identity.adapters.in.http.ProfileController;
import io.roomscanner.customer.identity.adapters.out.jdbc.H2Stores;
import io.roomscanner.customer.identity.application.CustomerProfileService;
import io.roomscanner.customer.identity.config.CustomerProfileConfiguration.PhoneChangeRecovery;
import io.roomscanner.customer.identity.domain.ProfilePolicy.Edit;
import io.roomscanner.customer.identity.domain.ProfilePolicy.Phone;
import io.roomscanner.customer.identity.domain.RegistrationForm;
import io.roomscanner.customer.identity.domain.ShardId;
import java.time.Instant;
import java.util.UUID;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.task.TaskSchedulingAutoConfiguration;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.scheduling.config.ScheduledTask;
import org.springframework.scheduling.config.ScheduledTaskHolder;
import org.springframework.scheduling.config.TaskExecutionOutcome;
import org.springframework.scheduling.config.TaskExecutionOutcome.Status;

public class CustomerProfileConfigurationTest {
  static ApplicationContextRunner runner() {
    return IdentityRegistrationConfigurationTest.runner()
        .withUserConfiguration(CustomerProfileConfiguration.class, ProfileController.class);
  }

  /** Start fresh pools and the real scheduler against the databases left by the failed edit. */
  public static void restartWithProfileOff(H2Stores stores) {
    // Make the abandoned change eligible on the first scheduled pass, regardless of wall time.
    stores
        .directorySql()
        .sql("UPDATE phone_change SET started_at = TIMESTAMP '2000-01-01 00:00:00'")
        .update();
    withProfileOff(stores)
        .run(
            context -> {
              assertThat(context).hasNotFailed();
              assertThat(context).doesNotHaveBean(ProfileController.class);
              assertThat(context).hasSingleBean(PhoneChangeRecovery.class);
              await().untilAsserted(() -> assertThat(openChanges(stores)).isZero());
            });
  }

  private static ApplicationContextRunner withProfileOff(H2Stores stores) {
    return runner()
        .withPropertyValues(
            "roomscanner.identity.profile.enabled=false",
            "roomscanner.identity.registration.enabled=true",
            "roomscanner.identity.sealing-key=" + KEY,
            "roomscanner.identity.directory.url="
                + ((JdbcDataSource) stores.directorySource).getURL(),
            "roomscanner.identity.shards.a.url="
                + ((JdbcDataSource) stores.shardSources.get(ShardId.A)).getURL(),
            "roomscanner.identity.shards.b.url="
                + ((JdbcDataSource) stores.shardSources.get(ShardId.B)).getURL());
  }

  private static int openChanges(H2Stores stores) {
    return stores
        .directorySql()
        .sql("SELECT COUNT(*) FROM phone_change")
        .query(Integer.class)
        .single();
  }

  private static UUID register(H2Stores stores) {
    return IdentityRegistrationConfiguration.create(
            stores.directorySource, stores.shardSources, properties(KEY))
        .register(
            new RegistrationForm(
                "a@example.com",
                "+81",
                "312345678",
                "JP",
                "1990-01-01",
                "P1234567",
                "Synthetic1!",
                "Synthetic1!"))
        .customerId();
  }

  @Test
  void theProfileIsOffByDefault() {
    runner()
        .run(
            context -> {
              assertThat(context).hasNotFailed();
              assertThat(context).doesNotHaveBean(ProfileController.class);
              assertThat(context).doesNotHaveBean(CustomerProfileService.class);
              assertThat(context).doesNotHaveBean(PhoneChangeRecovery.class);
            });
  }

  @Test
  void theProfileNeedsRegistrationAndSignIn() {
    var enabled = runner().withPropertyValues("roomscanner.identity.profile.enabled=true");
    enabled.run(context -> assertThat(context).hasFailed());

    // These databases have no schema, so settling fails and must be contained.
    var registration =
        enabled.withPropertyValues(
            "roomscanner.identity.registration.enabled=true",
            "roomscanner.identity.sealing-key=" + KEY,
            "roomscanner.identity.directory.url=jdbc:h2:mem:profile-directory",
            "roomscanner.identity.shards.a.url=jdbc:h2:mem:profile-a",
            "roomscanner.identity.shards.b.url=jdbc:h2:mem:profile-b");
    registration.run(context -> assertThat(context).hasFailed());

    registration
        // Connects on first use, and nothing here uses it.
        .withBean(
            StringRedisTemplate.class,
            () -> new StringRedisTemplate(new LettuceConnectionFactory("127.0.0.1", 1)))
        .withPropertyValues(
            "roomscanner.identity.sign-in.enabled=true",
            "roomscanner.identity.session.access-key=" + KEY)
        .run(
            context -> {
              assertThat(context).hasNotFailed();
              assertThat(context).hasSingleBean(ProfileController.class);
              assertThatCode(context.getBean(PhoneChangeRecovery.class)::settle)
                  .doesNotThrowAnyException();
            });
  }

  /** Recovery can wait for a lock or for a database that is down. Mail that is due must not. */
  @Test
  void mailIsRetriedWhileRecoveryWaits() {
    var stores = new H2Stores();
    UUID id = register(stores);
    stores.phoneClaims.claim(id, "+81387654321", UUID.randomUUID(), Instant.EPOCH);
    var transactions = new DataSourceTransactionManager(stores.directorySource);
    var lock = transactions.getTransaction(null);
    stores.directorySql().sql("SELECT * FROM account_route FOR UPDATE").query().listOfRows();

    withProfileOff(stores)
        // The scheduler as application.yml sets it up.
        .withInitializer(new ConfigDataApplicationContextInitializer())
        .withConfiguration(AutoConfigurations.of(TaskSchedulingAutoConfiguration.class))
        .withPropertyValues("roomscanner.identity.mail-retry-interval=20ms")
        .run(
            context -> {
              assertThat(context).hasNotFailed();
              var jobs = context.getBean(ScheduledTaskHolder.class);
              await().until(() -> last(jobs, "PhoneChangeRecovery").status() == Status.STARTED);
              Instant waiting = Instant.now();

              await()
                  .until(
                      () -> {
                        var mail = last(jobs, "ActivationMailRelay");
                        return mail.status() == Status.SUCCESS
                            && mail.executionTime().isAfter(waiting);
                      });

              assertThat(last(jobs, "PhoneChangeRecovery").status()).isEqualTo(Status.STARTED);
              assertThat(openChanges(stores)).isOne();
              transactions.rollback(lock);
              await().untilAsserted(() -> assertThat(openChanges(stores)).isZero());
            });
  }

  private static TaskExecutionOutcome last(ScheduledTaskHolder jobs, String name) {
    return jobs.getScheduledTasks().stream()
        .map(ScheduledTask::getTask)
        .filter(task -> task.toString().contains(name))
        .findFirst()
        .orElseThrow()
        .getLastExecutionOutcome();
  }

  @Test
  void theWiredServiceEditsARegisteredAccount() {
    var stores = new H2Stores();
    var id = register(stores);
    var profiles =
        CustomerProfileConfiguration.create(
            stores.directorySource, stores.shardSources, properties(KEY));
    var phone = new Phone("+81", "387654321");

    profiles.edit(id, new Edit(phone, null, null, false, null));

    assertThat(profiles.read(id).details().phone()).isEqualTo(phone);
    assertThat(profiles.read(id).details().passportNumber()).isEqualTo("P1234567");
  }
}
