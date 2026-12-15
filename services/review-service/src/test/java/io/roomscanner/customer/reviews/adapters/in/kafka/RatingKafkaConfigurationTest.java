package io.roomscanner.customer.reviews.adapters.in.kafka;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import io.roomscanner.customer.reviews.application.ProviderRatingService;
import org.junit.jupiter.api.Test;
import org.springframework.boot.kafka.autoconfigure.KafkaProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.kafka.core.DefaultKafkaConsumerFactory;
import org.springframework.kafka.listener.ContainerProperties;

class RatingKafkaConfigurationTest {
  @Test
  void runtimeIsOptInAndRequiresTrustedRoutingWhenEnabled() {
    new ApplicationContextRunner()
        .withUserConfiguration(RatingKafkaConfiguration.class)
        .run(context -> assertFalse(context.containsBean("ratingKafkaListener")));
    new ApplicationContextRunner()
        .withUserConfiguration(RatingKafkaConfiguration.class)
        .withBean(
            KafkaProperties.class,
            () -> {
              var properties = new KafkaProperties();
              properties.getProperties().put("security.protocol", "SASL_SSL");
              return properties;
            })
        .withPropertyValues(
            "reviews.ratings.kafka.enabled=true",
            "reviews.ratings.kafka.group-id=synthetic-ratings")
        .run(context -> assertNotNull(context.getStartupFailure()));
  }

  @Test
  void preservesSecurityPropertiesAndPinsReliableClientSettings() {
    var properties = new KafkaProperties();
    properties.getProperties().put("security.protocol", "SASL_SSL");
    var config = new RatingKafkaConfiguration();
    var factory = config.ratingListenerFactory(properties, "synthetic-ratings");
    var consumer =
        ((DefaultKafkaConsumerFactory<?, ?>) factory.getConsumerFactory())
            .getConfigurationProperties();
    assertEquals(false, consumer.get("enable.auto.commit"));
    assertEquals(false, consumer.get("allow.auto.create.topics"));
    assertEquals("synthetic-ratings", consumer.get("group.id"));
    assertEquals("read_committed", consumer.get("isolation.level"));
    assertEquals("SASL_SSL", consumer.get("security.protocol"));
    assertEquals(ContainerProperties.AckMode.RECORD, factory.getContainerProperties().getAckMode());
    assertTrue(factory.getContainerProperties().isSyncCommits());
    assertTrue(factory.getContainerProperties().isMissingTopicsFatal());
    var producer = config.ratingProducerFactory(properties);
    try {
      assertEquals("all", producer.getConfigurationProperties().get("acks"));
      assertEquals(true, producer.getConfigurationProperties().get("enable.idempotence"));
      assertEquals("SASL_SSL", producer.getConfigurationProperties().get("security.protocol"));
      assertNotNull(config.ratingKafkaListener(mock(ProviderRatingService.class), producer));
    } finally {
      producer.destroy();
    }
  }

  @Test
  void refusesPlaintextAndDisabledHostnameChecks() {
    var properties = new KafkaProperties();
    var config = new RatingKafkaConfiguration();
    assertThrows(
        IllegalStateException.class,
        () -> config.ratingListenerFactory(properties, "synthetic-ratings"));
    assertThrows(IllegalStateException.class, () -> config.ratingProducerFactory(properties));
    properties.getProperties().put("security.protocol", "SASL_SSL");
    properties.getProperties().put("ssl.endpoint.identification.algorithm", "");
    assertThrows(
        IllegalStateException.class,
        () -> config.ratingListenerFactory(properties, "synthetic-ratings"));
  }

  @Test
  void refusesBlankConsumerGroupsAndInvalidHostnameAlgorithms() {
    var properties = new KafkaProperties();
    properties.getProperties().put("security.protocol", "SASL_SSL");
    var config = new RatingKafkaConfiguration();
    assertThrows(IllegalStateException.class, () -> config.ratingListenerFactory(properties, " "));
    assertThrows(IllegalStateException.class, () -> config.ratingListenerFactory(properties, null));
    properties.getProperties().put("ssl.endpoint.identification.algorithm", " ");
    assertThrows(
        IllegalStateException.class,
        () -> config.ratingListenerFactory(properties, "synthetic-ratings"));
    properties.getProperties().put("ssl.endpoint.identification.algorithm", null);
    assertThrows(IllegalStateException.class, () -> config.ratingProducerFactory(properties));
  }
}
