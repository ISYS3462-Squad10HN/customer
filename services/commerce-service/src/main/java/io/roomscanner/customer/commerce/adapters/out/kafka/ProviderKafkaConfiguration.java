package io.roomscanner.customer.commerce.adapters.out.kafka;

import io.roomscanner.customer.commerce.CommerceError;
import io.roomscanner.customer.commerce.adapters.out.RoomListing;
import io.roomscanner.customer.commerce.application.OwnerDecisionService;
import java.time.Duration;
import java.util.Map;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.kafka.autoconfigure.KafkaConfigBuilder;
import org.springframework.boot.kafka.autoconfigure.KafkaProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.RecoverableDataAccessException;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory;
import org.springframework.kafka.core.DefaultKafkaConsumerFactory;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.ContainerProperties.AckMode;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.support.LoggingProducerListener;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.transaction.TransactionSystemException;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.backoff.BackOff;
import org.springframework.util.backoff.ExponentialBackOff;
import tools.jackson.core.JacksonException;

/** Replaces the simulated owner with the Provider Portal's Kafka topics. Off by default. */
@Configuration(proxyBeanMethods = false)
@Profile("commerce")
@ConditionalOnProperty(name = "commerce.provider.kafka.enabled", havingValue = "true")
class ProviderKafkaConfiguration {
  /**
   * Owns the partner producer. A KafkaTemplate bean here would replace the one Boot creates for the
   * local relay.
   */
  static final class Producer implements DisposableBean {
    private final DefaultKafkaProducerFactory<String, byte[]> factory;
    final KafkaTemplate<String, byte[]> template;

    Producer(Map<String, Object> config) {
      factory =
          new DefaultKafkaProducerFactory<>(
              config, new StringSerializer(), new ByteArraySerializer());
      template = new KafkaTemplate<>(factory);
      // The default failure log prints the message key, which can be a customer ID.
      var failures = new LoggingProducerListener<String, byte[]>();
      failures.setIncludeContents(false);
      template.setProducerListener(failures);
    }

    @Override
    public void destroy() {
      factory.destroy();
    }
  }

  @Bean
  Producer providerProducer(KafkaProperties properties) {
    return producer(properties);
  }

  static Producer producer(KafkaProperties properties) {
    var config = KafkaConfigBuilder.of(properties).producer().build();
    requireSecure(config);
    config.put(ProducerConfig.ENABLE_IDEMPOTENCE_CONFIG, true);
    config.put(ProducerConfig.ACKS_CONFIG, "all");
    config.put(ProducerConfig.MAX_BLOCK_MS_CONFIG, 500);
    config.put(ProducerConfig.REQUEST_TIMEOUT_MS_CONFIG, 1000);
    config.put(ProducerConfig.DELIVERY_TIMEOUT_MS_CONFIG, 1800);
    return new Producer(config);
  }

  @Bean
  ProviderMessages providerMessages(Producer providerProducer) {
    return new ProviderMessages(providerProducer.template);
  }

  // Spring Boot gives a default candidate to its own listeners too. The local relay's assignment
  // would then clear this one, and no quote would ever be sent.
  @Bean(defaultCandidate = false)
  ProviderQuoteAssignment providerQuoteAssignment() {
    return new ProviderQuoteAssignment();
  }

  @Bean
  ConcurrentKafkaListenerContainerFactory<String, byte[]> providerQuoteReplies(
      KafkaProperties properties,
      @Qualifier("providerQuoteAssignment") ProviderQuoteAssignment assignment) {
    // A customer is waiting for the newest reply. Older ones have nobody left to answer.
    var factory = listeners(properties, "latest");
    factory.getContainerProperties().setConsumerRebalanceListener(assignment);
    factory.setRecordInterceptor(assignment);
    return factory;
  }

  @Bean
  ConcurrentKafkaListenerContainerFactory<String, byte[]> providerDecisions(
      KafkaProperties properties, Producer providerProducer) {
    var factory = listeners(properties, "earliest");
    factory.setCommonErrorHandler(deadLetters(providerProducer.template));
    return factory;
  }

  static DefaultErrorHandler deadLetters(KafkaTemplate<String, byte[]> template) {
    var recoverer =
        new DeadLetterPublishingRecoverer(
            template, (message, error) -> new TopicPartition(message.topic() + ".dlq", -1));
    var handler = new DefaultErrorHandler(recoverer);
    handler.setBackOffFunction((message, failure) -> retries(failure));
    // Reading the same bytes again cannot help.
    handler.addNotRetryableExceptions(
        IllegalArgumentException.class, JacksonException.class, CommerceError.class);
    return handler;
  }

  /**
   * A database outage is retried until it ends. Setting the decision aside would lose a refund or a
   * release, and the next decision would fail the same way.
   */
  static BackOff retries(Exception failure) {
    var retries = new ExponentialBackOff(1000, 2);
    retries.setMaxInterval(10_000);
    if (!isDatabaseOutage(failure)) retries.setMaxAttempts(6);
    return retries;
  }

  private static boolean isDatabaseOutage(Throwable failure) {
    for (var cause = failure; cause != null; cause = cause.getCause())
      if (cause instanceof DataAccessResourceFailureException
          || cause instanceof TransientDataAccessException
          || cause instanceof RecoverableDataAccessException
          || cause instanceof CannotCreateTransactionException
          || cause instanceof TransactionSystemException) return true;
    return false;
  }

  static ConcurrentKafkaListenerContainerFactory<String, byte[]> listeners(
      KafkaProperties properties, String offsetReset) {
    var config = KafkaConfigBuilder.of(properties).consumer().build();
    requireSecure(config);
    config.put(ConsumerConfig.ALLOW_AUTO_CREATE_TOPICS_CONFIG, false);
    config.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, offsetReset);
    config.put(ConsumerConfig.ISOLATION_LEVEL_CONFIG, "read_committed");
    config.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, false);
    var factory = new ConcurrentKafkaListenerContainerFactory<String, byte[]>();
    factory.setConsumerFactory(
        new DefaultKafkaConsumerFactory<>(
            config, new StringDeserializer(), new ByteArrayDeserializer()));
    factory.setAutoStartup(properties.getListener().isAutoStartup());
    factory.getContainerProperties().setAckMode(AckMode.RECORD);
    factory.getContainerProperties().setMissingTopicsFatal(true);
    return factory;
  }

  @Bean
  ProviderQuoteExchange providerQuoteExchange(
      ProviderMessages messages,
      RoomListing listing,
      @Qualifier("providerQuoteAssignment") ProviderQuoteAssignment assignment,
      @Value("${commerce.provider.kafka.quote-reply-group:}") String replyGroup) {
    if (replyGroup.isBlank())
      throw new IllegalStateException(
          "Provider quotes over Kafka need commerce.provider.kafka.quote-reply-group, unique to"
              + " each running instance");
    return new ProviderQuoteExchange(messages, listing, assignment, Duration.ofSeconds(2));
  }

  // Preserve the default scheduler for local payment/settlement/recovery jobs. Kafka
  // acknowledgement
  // waits and a batch of Provider commands must not occupy its worker.
  @Bean(name = "taskScheduler")
  @ConditionalOnMissingBean(name = "taskScheduler")
  ThreadPoolTaskScheduler commerceTaskScheduler() {
    return scheduler("commerce-recovery-");
  }

  @Bean
  ThreadPoolTaskScheduler providerBookingScheduler() {
    return scheduler("provider-dispatch-");
  }

  static ThreadPoolTaskScheduler scheduler(String prefix) {
    var scheduler = new ThreadPoolTaskScheduler();
    scheduler.setPoolSize(1);
    scheduler.setThreadNamePrefix(prefix);
    return scheduler;
  }

  @Bean
  ProviderBookingDispatcher providerBookingDispatcher(
      JdbcTemplate jdbc, TransactionTemplate tx, ProviderMessages messages) {
    return new ProviderBookingDispatcher(jdbc, tx, messages);
  }

  @Bean
  ProviderBookingReplies providerBookingReplies(JdbcTemplate jdbc, OwnerDecisionService decisions) {
    return new ProviderBookingReplies(jdbc, decisions);
  }

  static void requireSecure(Map<String, Object> config) {
    var hostnameCheck =
        String.valueOf(config.getOrDefault("ssl.endpoint.identification.algorithm", "https"));
    if (!"SASL_SSL".equals(config.get("security.protocol"))
        || !"https".equalsIgnoreCase(hostnameCheck))
      throw new IllegalStateException(
          "A partner Kafka link requires authenticated TLS and hostname verification");
  }
}
