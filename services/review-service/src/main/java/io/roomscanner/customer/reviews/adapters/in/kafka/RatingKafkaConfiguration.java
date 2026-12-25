package io.roomscanner.customer.reviews.adapters.in.kafka;

import io.roomscanner.customer.reviews.application.ProviderRatingService;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.kafka.autoconfigure.KafkaConfigBuilder;
import org.springframework.boot.kafka.autoconfigure.KafkaProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.annotation.EnableKafka;
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory;
import org.springframework.kafka.core.DefaultKafkaConsumerFactory;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.CommonContainerStoppingErrorHandler;
import org.springframework.kafka.listener.ContainerProperties;

@Configuration(proxyBeanMethods = false)
@EnableKafka
@ConditionalOnProperty(name = "reviews.ratings.kafka.enabled", havingValue = "true")
public class RatingKafkaConfiguration {
  @Bean
  ConcurrentKafkaListenerContainerFactory<String, byte[]> ratingListenerFactory(
      KafkaProperties properties, @Value("${reviews.ratings.kafka.group-id:}") String groupId) {
    return listenerFactory(properties, groupId);
  }

  static ConcurrentKafkaListenerContainerFactory<String, byte[]> listenerFactory(
      KafkaProperties properties, String groupId) {
    if (groupId == null || groupId.isBlank())
      throw new IllegalStateException("Ratings consumer group is required");
    var consumer = KafkaConfigBuilder.of(properties).consumer().build();
    requireSecure(consumer);
    consumer.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, false);
    consumer.put(ConsumerConfig.GROUP_ID_CONFIG, groupId);
    consumer.put(ConsumerConfig.ALLOW_AUTO_CREATE_TOPICS_CONFIG, false);
    consumer.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
    consumer.put(ConsumerConfig.ISOLATION_LEVEL_CONFIG, "read_committed");
    consumer.put(ConsumerConfig.MAX_POLL_RECORDS_CONFIG, 1);
    consumer.put(ConsumerConfig.MAX_POLL_INTERVAL_MS_CONFIG, 900000);
    var factory = new ConcurrentKafkaListenerContainerFactory<String, byte[]>();
    factory.setConsumerFactory(
        new DefaultKafkaConsumerFactory<>(
            consumer, new StringDeserializer(), new ByteArrayDeserializer()));
    factory.getContainerProperties().setAckMode(ContainerProperties.AckMode.RECORD);
    factory.getContainerProperties().setSyncCommits(true);
    factory.getContainerProperties().setMissingTopicsFatal(true);
    factory.setCommonErrorHandler(new CommonContainerStoppingErrorHandler());
    return factory;
  }

  @Bean(destroyMethod = "destroy", defaultCandidate = false)
  DefaultKafkaProducerFactory<String, byte[]> ratingProducerFactory(KafkaProperties properties) {
    return producerFactory(properties);
  }

  static DefaultKafkaProducerFactory<String, byte[]> producerFactory(KafkaProperties properties) {
    var producer = KafkaConfigBuilder.of(properties).producer().build();
    requireSecure(producer);
    producer.put(ProducerConfig.ACKS_CONFIG, "all");
    producer.put(ProducerConfig.ENABLE_IDEMPOTENCE_CONFIG, true);
    producer.put(ProducerConfig.RETRIES_CONFIG, 2);
    producer.put(ProducerConfig.DELIVERY_TIMEOUT_MS_CONFIG, 10000);
    producer.put(ProducerConfig.REQUEST_TIMEOUT_MS_CONFIG, 3000);
    producer.put(ProducerConfig.MAX_BLOCK_MS_CONFIG, 5000);
    return new DefaultKafkaProducerFactory<>(
        producer, new StringSerializer(), new ByteArraySerializer());
  }

  @Bean
  RatingKafkaListener ratingKafkaListener(
      ProviderRatingService ratings,
      @Qualifier("ratingProducerFactory")
          DefaultKafkaProducerFactory<String, byte[]> ratingProducerFactory) {
    return new RatingKafkaListener(
        new RatingKafkaAdapter(ratings), new KafkaTemplate<>(ratingProducerFactory));
  }

  private static void requireSecure(java.util.Map<String, Object> properties) {
    if (!"SASL_SSL".equals(properties.get("security.protocol"))
        || !"https"
            .equalsIgnoreCase(
                String.valueOf(
                    properties.getOrDefault("ssl.endpoint.identification.algorithm", "https")))) {
      throw new IllegalStateException(
          "Ratings requires authenticated TLS with hostname verification");
    }
  }
}
