package io.roomscanner.customer.identity.config;

import static io.roomscanner.customer.identity.config.IdentityRegistrationConfigurationTest.KEY;
import static io.roomscanner.customer.identity.config.IdentityRegistrationConfigurationTest.properties;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import io.roomscanner.customer.identity.adapters.in.http.ProfileController;
import io.roomscanner.customer.identity.adapters.out.jdbc.H2Stores;
import io.roomscanner.customer.identity.application.CustomerProfileService;
import io.roomscanner.customer.identity.config.CustomerProfileConfiguration.PhoneChangeRecovery;
import io.roomscanner.customer.identity.domain.ProfilePolicy.Edit;
import io.roomscanner.customer.identity.domain.ProfilePolicy.Phone;
import io.roomscanner.customer.identity.domain.RegistrationForm;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;

class CustomerProfileConfigurationTest {
  static ApplicationContextRunner runner() {
    return IdentityRegistrationConfigurationTest.runner()
        .withUserConfiguration(CustomerProfileConfiguration.class, ProfileController.class);
  }

  @Test
  void theProfileIsOffByDefault() {
    runner()
        .run(
            context -> {
              assertThat(context).hasNotFailed();
              assertThat(context).doesNotHaveBean(ProfileController.class);
              assertThat(context).doesNotHaveBean(CustomerProfileService.class);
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

  @Test
  void theWiredServiceEditsARegisteredAccount() {
    var stores = new H2Stores();
    var id =
        IdentityRegistrationConfiguration.create(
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
    var profiles =
        CustomerProfileConfiguration.create(
            stores.directorySource, stores.shardSources, properties(KEY));
    var phone = new Phone("+81", "387654321");

    profiles.edit(id, new Edit(phone, null, null, false, null));

    assertThat(profiles.read(id).details().phone()).isEqualTo(phone);
    assertThat(profiles.read(id).details().passportNumber()).isEqualTo("P1234567");
  }
}
