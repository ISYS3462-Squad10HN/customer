package io.roomscanner.customer.discovery.fixtures;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.kafka.autoconfigure.KafkaProperties;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.kafka.listener.ConcurrentMessageListenerContainer;

/** Runs the synthetic PMS beside Discovery with its own broker login. */
@TestConfiguration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "discovery.catalogue.pms", havingValue = "true")
class FixturePmsConfiguration {
  @Bean
  FixturePms fixturePms() {
    return new FixturePms();
  }

  @Bean
  ConcurrentMessageListenerContainer<String, byte[]> fixturePmsListener(
      FixturePms pms,
      KafkaProperties properties,
      @Value("${fixture.pms-kafka-password:}") String password) {
    return FixtureProviderPortalConfiguration.listen(
        pms, properties, "pms-fixture", password, "roomscanner.pms.fixture");
  }
}
