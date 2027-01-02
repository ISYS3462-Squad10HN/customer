package io.roomscanner.customer.reviews.adapters.in.kafka;

import io.roomscanner.customer.reviews.application.ReviewEligibilityProjectionService;
import io.roomscanner.customer.reviews.application.port.ReviewEligibilityAvailability;
import io.roomscanner.customer.reviews.application.port.ReviewShardRepository;
import java.time.Clock;
import java.util.Map;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.boot.kafka.autoconfigure.KafkaConfigBuilder;
import org.springframework.boot.kafka.autoconfigure.KafkaProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
public class ReviewEvidenceKafkaConfiguration {
  @Bean
  @ConditionalOnProperty(name = "reviews.eligibility.kafka.enabled", havingValue = "true")
  ReviewEvidenceKafkaConsumer reviewEvidenceConsumer(
      ReviewShardRepository repository,
      KafkaProperties kafka,
      @Value("${reviews.eligibility.kafka.resend-started-at:}") String resendStartedAt,
      @Value("${reviews.eligibility.kafka.resend-start-offsets:}") String resendStartOffsets,
      @Value("${reviews.eligibility.kafka.resend-end-offsets:}") String resendEndOffsets) {
    var clock = Clock.systemUTC();
    var receipt =
        ReviewEvidenceReplayReceipt.parse(
            resendStartedAt, resendStartOffsets, resendEndOffsets, clock);
    var properties = consumerProperties(kafka);
    var projection = new ReviewEligibilityProjectionService(repository);
    var replay =
        new ReviewEvidenceReplay(receipt, projection::applyTrusted, clock, System::nanoTime);
    return new ReviewEvidenceKafkaConsumer(
        () ->
            new KafkaConsumer<>(properties, new StringDeserializer(), new ByteArrayDeserializer()),
        replay);
  }

  static Map<String, Object> consumerProperties(KafkaProperties kafka) {
    var properties = KafkaConfigBuilder.of(kafka).consumer().build();
    if (!"SASL_SSL".equals(properties.get("security.protocol"))
        || !"https"
            .equalsIgnoreCase(
                String.valueOf(
                    properties.getOrDefault("ssl.endpoint.identification.algorithm", "https")))) {
      throw new IllegalStateException(
          "Review evidence requires authenticated TLS with hostname verification");
    }
    properties.remove(ConsumerConfig.GROUP_ID_CONFIG);
    properties.remove(ConsumerConfig.GROUP_INSTANCE_ID_CONFIG);
    properties.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, false);
    properties.put(ConsumerConfig.ALLOW_AUTO_CREATE_TOPICS_CONFIG, false);
    properties.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "none");
    properties.put(ConsumerConfig.ISOLATION_LEVEL_CONFIG, "read_committed");
    properties.put(ConsumerConfig.MAX_POLL_RECORDS_CONFIG, 16);
    properties.put(ConsumerConfig.METADATA_MAX_AGE_CONFIG, 5000);
    return properties;
  }

  @Bean
  HealthIndicator reviewEligibilityKafka(
      ObjectProvider<ReviewEligibilityAvailability> availability) {
    return () -> {
      var gate = availability.getIfAvailable();
      // UNKNOWN ranks below UP in aggregate health. Only the dedicated group maps it to 503.
      return gate != null && gate.available() ? Health.up().build() : Health.unknown().build();
    };
  }
}
