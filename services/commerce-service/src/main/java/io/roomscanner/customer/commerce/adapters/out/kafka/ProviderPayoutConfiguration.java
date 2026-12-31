package io.roomscanner.customer.commerce.adapters.out.kafka;

import io.roomscanner.customer.commerce.adapters.out.kafka.ProviderKafkaConfiguration.Producer;
import io.roomscanner.customer.commerce.application.HotelAccounts;
import io.roomscanner.customer.commerce.application.PayoutAccountService;
import java.time.Clock;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.kafka.autoconfigure.KafkaProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory;

/** Lets the Provider Portal set up payouts. Off by default, and needs the partner Kafka link. */
@Configuration(proxyBeanMethods = false)
@Profile("commerce")
@ConditionalOnProperty(
    name = {"commerce.provider.kafka.enabled", "commerce.provider.payout-accounts.enabled"},
    havingValue = "true")
class ProviderPayoutConfiguration {
  @Bean
  PayoutAccountService payoutAccountService(JdbcTemplate db, HotelAccounts accounts) {
    return new PayoutAccountService(db, accounts);
  }

  /** The provider is waiting on the page, so an older request has nobody left to answer. */
  @Bean
  ConcurrentKafkaListenerContainerFactory<String, byte[]> providerPayoutRequests(
      KafkaProperties properties) {
    return ProviderKafkaConfiguration.listeners(properties, "latest");
  }

  @Bean
  ProviderPayoutAccounts providerPayoutAccounts(
      Producer providerProducer, PayoutAccountService accounts, Clock clock) {
    return new ProviderPayoutAccounts(providerProducer.template, accounts, clock);
  }
}
