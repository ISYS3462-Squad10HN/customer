package io.roomscanner.customer.notification;

import io.roomscanner.customer.notification.adapters.in.NoticeReceiver;
import io.roomscanner.customer.notification.adapters.out.NotificationStore;
import java.util.Map;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.common.TopicPartition;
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
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory;
import org.springframework.kafka.core.DefaultKafkaConsumerFactory;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.ContainerProperties.AckMode;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.support.LoggingProducerListener;
import org.springframework.util.backoff.ExponentialBackOff;

/** Receives customer notices from Commerce. Needs delivery to be on. Off by default. */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(
    name = {"notification.delivery.enabled", "notification.notices.enabled"},
    havingValue = "true")
class NoticeKafkaConfiguration {
  static final String REFUSED = "roomscanner.cp.notification.notice.dlq";

  @Bean
  NoticeReceiver noticeReceiver(NotificationStore store) {
    return new NoticeReceiver(store);
  }

  @Bean(destroyMethod = "destroy", defaultCandidate = false)
  DefaultKafkaProducerFactory<String, byte[]> refusedNotices(KafkaProperties properties) {
    var config = KafkaConfigBuilder.of(properties).producer().build();
    requireSecure(config);
    config.put(ProducerConfig.ENABLE_IDEMPOTENCE_CONFIG, true);
    config.put(ProducerConfig.ACKS_CONFIG, "all");
    return new DefaultKafkaProducerFactory<>(
        config, new StringSerializer(), new ByteArraySerializer());
  }

  @Bean
  ConcurrentKafkaListenerContainerFactory<String, byte[]> notices(
      KafkaProperties properties,
      @Qualifier("refusedNotices") DefaultKafkaProducerFactory<String, byte[]> refusedNotices) {
    var config = KafkaConfigBuilder.of(properties).consumer().build();
    requireSecure(config);
    config.put(ConsumerConfig.ALLOW_AUTO_CREATE_TOPICS_CONFIG, false);
    config.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
    config.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, false);
    var factory = new ConcurrentKafkaListenerContainerFactory<String, byte[]>();
    factory.setConsumerFactory(
        new DefaultKafkaConsumerFactory<>(
            config, new StringDeserializer(), new ByteArrayDeserializer()));
    factory.setAutoStartup(properties.getListener().isAutoStartup());
    factory.getContainerProperties().setAckMode(AckMode.RECORD);
    factory.getContainerProperties().setMissingTopicsFatal(true);
    var template = new KafkaTemplate<>(refusedNotices);
    // The default failure log prints the message key, which is the customer ID.
    var failures = new LoggingProducerListener<String, byte[]>();
    failures.setIncludeContents(false);
    template.setProducerListener(failures);
    factory.setCommonErrorHandler(setAsideRefused(template));
    return factory;
  }

  /** A refused message is set aside. Any other failure, such as a database outage, is retried. */
  static DefaultErrorHandler setAsideRefused(KafkaTemplate<String, byte[]> template) {
    var retries = new ExponentialBackOff(1000, 2);
    retries.setMaxInterval(10_000);
    var handler =
        new DefaultErrorHandler(
            new DeadLetterPublishingRecoverer(
                template, (message, error) -> new TopicPartition(REFUSED, -1)),
            retries);
    handler.addNotRetryableExceptions(IllegalArgumentException.class);
    return handler;
  }

  private static void requireSecure(Map<String, Object> config) {
    var hostnameCheck =
        String.valueOf(config.getOrDefault("ssl.endpoint.identification.algorithm", "https"));
    if (!"SASL_SSL".equals(config.get("security.protocol"))
        || !"https".equalsIgnoreCase(hostnameCheck))
      throw new IllegalStateException(
          "Customer notices need authenticated TLS and hostname verification");
  }
}
