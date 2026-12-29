package io.roomscanner.customer.identity.config;

import io.roomscanner.customer.identity.adapters.out.jdbc.JdbcAccountDirectory;
import io.roomscanner.customer.identity.adapters.out.jdbc.JdbcPhoneClaims;
import io.roomscanner.customer.identity.adapters.out.jdbc.JdbcProfiles;
import io.roomscanner.customer.identity.application.CustomerProfileService;
import io.roomscanner.customer.identity.config.IdentityRegistrationConfiguration.IdentityDatabases;
import io.roomscanner.customer.identity.domain.ShardId;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.util.EnumMap;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * Phone changes must still settle after the public profile is switched off (#102). Recovery needs
 * only the registration databases and scheduler. ProfileController gates HTTP access separately.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "roomscanner.identity.registration.enabled", havingValue = "true")
class CustomerProfileConfiguration {
  // A request ends within seconds, because every store call is cut off (IdentityDatabases).
  private static final Duration SETTLE_AFTER = Duration.ofMinutes(2);

  @Bean
  CustomerProfileService customerProfileService(
      IdentityDatabases databases, IdentityRegistrationProperties properties) {
    return create(databases.directory, databases.shards, properties);
  }

  static CustomerProfileService create(
      DataSource directory,
      Map<ShardId, DataSource> shardSources,
      IdentityRegistrationProperties properties) {
    var accounts = JdbcClient.create(directory);
    var transactions = IdentityRegistrationConfiguration.transactions(directory);
    Map<ShardId, JdbcProfiles> shards = new EnumMap<>(ShardId.class);
    shardSources.forEach(
        (id, source) ->
            shards.put(
                id,
                new JdbcProfiles(
                    JdbcClient.create(source),
                    IdentityRegistrationConfiguration.transactions(source))));
    return new CustomerProfileService(
        new JdbcAccountDirectory(accounts, transactions),
        new JdbcPhoneClaims(accounts, transactions),
        shards::get,
        IdentityRegistrationConfiguration.sealer(properties, new SecureRandom()),
        UUID::randomUUID,
        Clock.systemUTC(),
        SETTLE_AFTER);
  }

  @Bean
  PhoneChangeRecovery phoneChangeRecovery(CustomerProfileService profiles) {
    return new PhoneChangeRecovery(profiles);
  }

  /** Settles phone changes that a crash or an outage left halfway. */
  static final class PhoneChangeRecovery {
    private final CustomerProfileService profiles;

    PhoneChangeRecovery(CustomerProfileService profiles) {
      this.profiles = profiles;
    }

    @Scheduled(fixedDelayString = "PT1M")
    void settle() {
      profiles.settleUnfinished(50);
    }
  }
}
