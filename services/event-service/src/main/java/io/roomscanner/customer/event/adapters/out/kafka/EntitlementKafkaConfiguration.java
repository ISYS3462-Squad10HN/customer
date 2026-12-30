package io.roomscanner.customer.event.adapters.out.kafka;

import io.roomscanner.customer.event.application.EventFavouriteService.PremiumEntitlements;
import java.util.Map;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.kafka.autoconfigure.KafkaConfigBuilder;
import org.springframework.boot.kafka.autoconfigure.KafkaProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.core.DefaultKafkaConsumerFactory;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.listener.ConcurrentMessageListenerContainer;
import org.springframework.kafka.listener.ContainerProperties;
import org.springframework.kafka.requestreply.ReplyingKafkaTemplate;

/** Reads Premium from Commerce over Kafka. Off by default. */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "roomscanner.event.entitlements.enabled", havingValue = "true")
class EntitlementKafkaConfiguration {
  /** Every running instance reads all answers and keeps its own. */
  static final String GROUP_PREFIX = "roomscanner.cp.event.entitlement.";

  @Bean(destroyMethod = "destroy", defaultCandidate = false)
  DefaultKafkaProducerFactory<String, byte[]> entitlementQuestionProducer(
      KafkaProperties properties) {
    var config = KafkaConfigBuilder.of(properties).producer().build();
    requireSecure(config);
    // A customer is waiting, so a broker outage must show quickly.
    config.put(ProducerConfig.MAX_BLOCK_MS_CONFIG, 1000);
    config.put(ProducerConfig.REQUEST_TIMEOUT_MS_CONFIG, 1000);
    config.put(ProducerConfig.DELIVERY_TIMEOUT_MS_CONFIG, 2000);
    return new DefaultKafkaProducerFactory<>(
        config, new StringSerializer(), new ByteArraySerializer());
  }

  // Not a default candidate, so Boot still creates the template of the suggestion exchange.
  @Bean(defaultCandidate = false)
  ReplyingKafkaTemplate<String, byte[], byte[]> entitlementExchange(
      KafkaProperties properties,
      @Qualifier("entitlementQuestionProducer")
          DefaultKafkaProducerFactory<String, byte[]> entitlementQuestionProducer) {
    var config = KafkaConfigBuilder.of(properties).consumer().build();
    requireSecure(config);
    config.put(ConsumerConfig.ALLOW_AUTO_CREATE_TOPICS_CONFIG, false);
    config.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "latest");
    config.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, false);
    var container = new ContainerProperties(KafkaPremiumEntitlements.REPLY);
    container.setGroupId(GROUP_PREFIX + UUID.randomUUID());
    // Without the broker the service still starts, and Premium stays unavailable until it is back.
    container.setMissingTopicsFatal(false);
    var template =
        new ReplyingKafkaTemplate<String, byte[], byte[]>(
            entitlementQuestionProducer,
            new ConcurrentMessageListenerContainer<>(
                new DefaultKafkaConsumerFactory<>(
                    config, new StringDeserializer(), new ByteArrayDeserializer()),
                container));
    template.setSharedReplyTopic(true);
    template.setAutoStartup(properties.getListener().isAutoStartup());
    return template;
  }

  @Bean
  PremiumEntitlements premiumEntitlements(
      @Qualifier("entitlementExchange")
          ReplyingKafkaTemplate<String, byte[], byte[]> entitlementExchange) {
    return new KafkaPremiumEntitlements(entitlementExchange);
  }

  private static void requireSecure(Map<String, Object> config) {
    var hostnameCheck =
        String.valueOf(config.getOrDefault("ssl.endpoint.identification.algorithm", "https"));
    if (!"SASL_SSL".equals(config.get("security.protocol"))
        || !"https".equalsIgnoreCase(hostnameCheck))
      throw new IllegalStateException(
          "Premium questions need authenticated TLS and hostname verification");
  }
}
