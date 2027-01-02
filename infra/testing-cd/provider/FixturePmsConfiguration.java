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
  private static final String USER = "pms-fixture";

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
        pms, properties, USER, password, "roomscanner.pms.fixture");
  }

  /** Off by default: Commerce uses these topics only once its own PMS link is switched on. */
  @Bean
  @ConditionalOnProperty(name = "fixture.pms-bookings", havingValue = "true")
  FixtureBookingLink fixturePmsBookings(
      KafkaProperties properties, @Value("${fixture.pms-kafka-password:}") String password) {
    return FixtureProviderPortalConfiguration.bookingLink(
        FixturePmsBookings::new, properties, USER, password);
  }

  /** Proposed rating exchanges stay off until their Testing-only topics and ACLs exist. */
  @Bean
  @ConditionalOnProperty(name = "fixture.pms-ratings", havingValue = "true")
  FixturePmsRatings fixturePmsRatings() {
    return new FixturePmsRatings();
  }

  @Bean
  @ConditionalOnProperty(name = "fixture.pms-ratings", havingValue = "true")
  ConcurrentMessageListenerContainer<String, byte[]> fixturePmsRatingsListener(
      FixturePmsRatings ratings,
      KafkaProperties properties,
      @Value("${fixture.pms-kafka-password:}") String password) {
    return FixtureProviderPortalConfiguration.listen(
        ratings, properties, USER, password, "roomscanner.pms.fixture.ratings");
  }
}
