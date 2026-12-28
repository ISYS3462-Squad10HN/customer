package io.roomscanner.customer.commerce.adapters.out.kafka;

import io.roomscanner.customer.commerce.adapters.out.kafka.ProviderKafkaConfiguration.Producer;
import io.roomscanner.customer.commerce.application.PartnerOutcomes;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.kafka.autoconfigure.KafkaProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.transaction.support.TransactionTemplate;

/** Replaces the simulated partner with the PMS Kafka topics. Off by default. */
@Configuration(proxyBeanMethods = false)
@Profile("commerce")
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

  /** Payment recovery keeps its own worker when only this link is on. */
  @Bean(name = "taskScheduler")
  @ConditionalOnMissingBean(name = "taskScheduler")
  ThreadPoolTaskScheduler commerceTaskScheduler() {
    return ProviderKafkaConfiguration.scheduler("commerce-recovery-");
  }

  @Bean
  ThreadPoolTaskScheduler pmsScheduler() {
    return ProviderKafkaConfiguration.scheduler("pms-dispatch-");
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
