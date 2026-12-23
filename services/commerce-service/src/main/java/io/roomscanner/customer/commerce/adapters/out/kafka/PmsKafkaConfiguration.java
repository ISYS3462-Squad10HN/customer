package io.roomscanner.customer.commerce.adapters.out.kafka;

import io.roomscanner.customer.commerce.adapters.out.kafka.ProviderKafkaConfiguration.Producer;
import io.roomscanner.customer.commerce.application.PartnerOutcomes;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.kafka.autoconfigure.KafkaProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory;
import org.springframework.transaction.support.TransactionTemplate;

/** Replaces the simulated partner with the PMS Kafka topics. Off by default. */
@Configuration(proxyBeanMethods = false)
@Profile("commerce-demo")
@ConditionalOnProperty(name = "commerce.pms.kafka.enabled", havingValue = "true")
class PmsKafkaConfiguration {
  @Bean
  Producer pmsProducer(KafkaProperties properties) {
    return ProviderKafkaConfiguration.producer(properties);
  }

  @Bean
  ConcurrentKafkaListenerContainerFactory<String, byte[]> pmsReplies(
      KafkaProperties properties, Producer pmsProducer) {
    var factory = ProviderKafkaConfiguration.listeners(properties, "earliest");
    factory.setCommonErrorHandler(ProviderKafkaConfiguration.deadLetters(pmsProducer.template));
    return factory;
  }

  @Bean
  PmsDispatcher pmsDispatcher(JdbcTemplate jdbc, TransactionTemplate tx, Producer pmsProducer) {
    return new PmsDispatcher(jdbc, tx, pmsProducer.template);
  }

  @Bean
  PmsReplies pmsReplyListener(PartnerOutcomes outcomes) {
    return new PmsReplies(outcomes);
  }
}
