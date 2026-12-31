package io.roomscanner.customer.commerce.adapters.out.kafka;

import io.roomscanner.customer.commerce.adapters.out.kafka.ProviderKafkaConfiguration.Producer;
import io.roomscanner.customer.commerce.application.PremiumMembershipService;
import java.time.Clock;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.kafka.autoconfigure.KafkaProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory;

/** Answers the Event Service's Premium questions. Off by default. */
@Configuration(proxyBeanMethods = false)
@Profile("commerce")
@ConditionalOnProperty(name = "commerce.entitlements.enabled", havingValue = "true")
class EntitlementKafkaConfiguration {
  @Bean
  Producer entitlementProducer(KafkaProperties properties) {
    return ProviderKafkaConfiguration.producer(properties);
  }

  @Bean
  ConcurrentKafkaListenerContainerFactory<String, byte[]> entitlementQuestions(
      KafkaProperties properties) {
    // Nobody waits for an old question.
    var factory = ProviderKafkaConfiguration.listeners(properties, "latest");
    // Payments must start even when this link's topic is not ready.
    factory.getContainerProperties().setMissingTopicsFatal(false);
    return factory;
  }

  @Bean
  EntitlementReplies entitlementReplies(
      PremiumMembershipService memberships, Producer entitlementProducer) {
    return new EntitlementReplies(memberships, entitlementProducer.template, Clock.systemUTC());
  }
}
