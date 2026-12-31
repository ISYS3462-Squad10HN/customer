package io.roomscanner.customer.commerce.adapters.out.kafka;

import io.roomscanner.customer.commerce.adapters.out.kafka.ProviderKafkaConfiguration.Producer;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.kafka.autoconfigure.KafkaProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.transaction.support.TransactionTemplate;

/** Sends booking states to the Reviews Service. Off by default. */
@Configuration(proxyBeanMethods = false)
@Profile("commerce")
@ConditionalOnProperty(name = "commerce.review-evidence.enabled", havingValue = "true")
class ReviewEvidenceConfiguration {
  @Bean
  Producer evidenceProducer(KafkaProperties properties) {
    return ProviderKafkaConfiguration.producer(properties);
  }

  /** Payment recovery keeps its own worker when only this link is on. */
  @Bean(name = "taskScheduler")
  @ConditionalOnMissingBean(name = "taskScheduler")
  ThreadPoolTaskScheduler commerceTaskScheduler() {
    return ProviderKafkaConfiguration.scheduler("commerce-recovery-");
  }

  @Bean
  ThreadPoolTaskScheduler evidenceScheduler() {
    return ProviderKafkaConfiguration.scheduler("review-evidence-");
  }

  @Bean
  ReviewEvidenceDispatcher reviewEvidenceDispatcher(
      JdbcTemplate jdbc, TransactionTemplate tx, Producer evidenceProducer) {
    return new ReviewEvidenceDispatcher(jdbc, tx, evidenceProducer.template);
  }
}
