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

/** Sends customer notices to the Notification Service. Off by default. */
@Configuration(proxyBeanMethods = false)
@Profile("commerce")
@ConditionalOnProperty(name = "commerce.notices.enabled", havingValue = "true")
class CustomerNoticeConfiguration {
  @Bean
  Producer noticeProducer(KafkaProperties properties) {
    return ProviderKafkaConfiguration.producer(properties);
  }

  /** Payment recovery keeps its own worker when only this link is on. */
  @Bean(name = "taskScheduler")
  @ConditionalOnMissingBean(name = "taskScheduler")
  ThreadPoolTaskScheduler commerceTaskScheduler() {
    return ProviderKafkaConfiguration.scheduler("commerce-recovery-");
  }

  @Bean
  ThreadPoolTaskScheduler noticeScheduler() {
    return ProviderKafkaConfiguration.scheduler("customer-notice-");
  }

  @Bean
  CustomerNoticeDispatcher customerNoticeDispatcher(
      JdbcTemplate jdbc, TransactionTemplate tx, Producer noticeProducer) {
    return new CustomerNoticeDispatcher(jdbc, tx, noticeProducer.template);
  }
}
