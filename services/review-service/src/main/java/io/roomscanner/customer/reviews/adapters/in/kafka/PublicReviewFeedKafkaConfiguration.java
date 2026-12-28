package io.roomscanner.customer.reviews.adapters.in.kafka;

import io.roomscanner.customer.reviews.adapters.out.persistence.RedisPublicReviewCursors;
import io.roomscanner.customer.reviews.application.PublicReviewFeed;
import io.roomscanner.customer.reviews.application.port.ReviewShardRepository;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.kafka.autoconfigure.KafkaProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.kafka.annotation.EnableKafka;
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaTemplate;

@Configuration(proxyBeanMethods = false)
@EnableKafka
@ConditionalOnProperty(name = "reviews.public-feed.kafka.enabled", havingValue = "true")
public class PublicReviewFeedKafkaConfiguration {
  private static final int RECORD_OVERHEAD_BYTES = 1024;

  /** Supplied by the enrollment integration for the authenticated Provider principal. */
  public record ProviderGrants(Map<UUID, List<ReviewShardRepository>> routes) {}

  @Bean
  ConcurrentKafkaListenerContainerFactory<String, byte[]> publicReviewFeedListenerFactory(
      KafkaProperties properties, @Value("${reviews.public-feed.kafka.group-id}") String groupId) {
    return RatingKafkaConfiguration.listenerFactory(properties, groupId);
  }

  @Bean(destroyMethod = "destroy", defaultCandidate = false)
  DefaultKafkaProducerFactory<String, byte[]> publicReviewFeedProducerFactory(
      KafkaProperties properties) {
    return RatingKafkaConfiguration.producerFactory(properties);
  }

  @Bean
  PublicReviewFeedKafkaListener publicReviewFeedKafkaListener(
      ProviderGrants grants,
      StringRedisTemplate redis,
      @Value("${reviews.public-feed.kafka.cursor-ttl}") String cursorTtl,
      @Value("${reviews.public-feed.kafka.max-request-bytes}") int maxRequestBytes,
      @Value("${reviews.public-feed.kafka.max-reply-bytes}") int maxReplyBytes,
      @Qualifier("publicReviewFeedProducerFactory")
          DefaultKafkaProducerFactory<String, byte[]> producerFactory) {
    String requestLimit = ProducerConfig.MAX_REQUEST_SIZE_CONFIG;
    Object producerMax =
        producerFactory
            .getConfigurationProperties()
            .getOrDefault(
                requestLimit, ProducerConfig.configDef().defaultValues().get(requestLimit));
    if ((long) maxReplyBytes + RECORD_OVERHEAD_BYTES > Integer.parseInt(producerMax.toString())) {
      throw new IllegalArgumentException(
          "Public reply limit leaves insufficient Kafka framing space");
    }
    var feed =
        new PublicReviewFeed(
            grants.routes(), new RedisPublicReviewCursors(redis, Duration.parse(cursorTtl)));
    return new PublicReviewFeedKafkaListener(
        new PublicReviewFeedKafkaAdapter(feed, maxRequestBytes, maxReplyBytes),
        new KafkaTemplate<>(producerFactory));
  }
}
