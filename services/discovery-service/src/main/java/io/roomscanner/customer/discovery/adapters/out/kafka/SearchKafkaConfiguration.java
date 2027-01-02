package io.roomscanner.customer.discovery.adapters.out.kafka;

import io.roomscanner.customer.discovery.application.RoomLookup.CompatibleRoute;
import io.roomscanner.customer.discovery.application.SearchProviders;
import java.util.ArrayList;
import java.util.Map;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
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

@Configuration(proxyBeanMethods = false)
@EnableKafka
@ConditionalOnExpression(
    "${discovery.catalogue.enabled:false} or ${discovery.catalogue.pms:false} or"
        + " ${discovery.catalogue.rooms:false} or ${discovery.catalogue.full-text:false}")
class SearchKafkaConfiguration {
  @Bean
  ReplyAssignment replyAssignment() {
    return new ReplyAssignment();
  }

  @Bean
  String[] discoveryReplyTopics(
      @Value("${discovery.catalogue.enabled:false}") boolean exact,
      @Value("${discovery.catalogue.full-text:false}") boolean ranked,
      @Value("${discovery.catalogue.rooms:false}") boolean rooms,
      @Value("${discovery.catalogue.pms:false}") boolean pms) {
    var topics = new ArrayList<String>();
    if (exact || ranked) topics.add(SearchExchange.REPLY);
    if (rooms) topics.add(SearchExchange.ROOM_REPLY);
    if (pms)
      for (String area : new String[] {"cities", "providers", "rooms"})
        topics.add("pms.search." + area + ".response");
    return topics.toArray(String[]::new);
  }

  @Bean
  ConcurrentKafkaListenerContainerFactory<String, byte[]> searchReplies(
      KafkaProperties properties, ReplyAssignment assignment) {
    var config = KafkaConfigBuilder.of(properties).consumer().build();
    requireSecure(config);
    config.put(ConsumerConfig.ALLOW_AUTO_CREATE_TOPICS_CONFIG, false);
    config.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "latest");
    config.put(ConsumerConfig.ISOLATION_LEVEL_CONFIG, "read_committed");
    config.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, false);
    var factory = new ConcurrentKafkaListenerContainerFactory<String, byte[]>();
    factory.setConsumerFactory(
        new DefaultKafkaConsumerFactory<>(
            config, new StringDeserializer(), new ByteArrayDeserializer()));
    factory.getContainerProperties().setMissingTopicsFatal(true);
    factory.getContainerProperties().setConsumerRebalanceListener(assignment);
    factory.setRecordInterceptor(assignment);
    return factory;
  }

  @Bean(destroyMethod = "destroy")
  DefaultKafkaProducerFactory<String, byte[]> searchProducer(KafkaProperties properties) {
    var config = KafkaConfigBuilder.of(properties).producer().build();
    requireSecure(config);
    config.put(ProducerConfig.ENABLE_IDEMPOTENCE_CONFIG, true);
    config.put(ProducerConfig.ACKS_CONFIG, "all");
    config.put(ProducerConfig.MAX_BLOCK_MS_CONFIG, 500);
    config.put(ProducerConfig.REQUEST_TIMEOUT_MS_CONFIG, 1000);
    config.put(ProducerConfig.DELIVERY_TIMEOUT_MS_CONFIG, 1800);
    return new DefaultKafkaProducerFactory<>(
        config, new StringSerializer(), new ByteArraySerializer());
  }

  @Bean
  KafkaTemplate<String, byte[]> searchTemplate(
      DefaultKafkaProducerFactory<String, byte[]> searchProducer) {
    return new KafkaTemplate<>(searchProducer);
  }

  @Bean
  SearchExchange searchExchange(
      ReplyAssignment assignment,
      KafkaTemplate<String, byte[]> searchTemplate,
      @Value("${discovery.catalogue.reply-group:}") String replyGroup) {
    if (replyGroup.isBlank()) {
      throw new IllegalStateException(
          "Enabled partner search requires an explicit per-replica reply group");
    }
    return new SearchExchange(searchTemplate, assignment);
  }

  @Bean
  @ConditionalOnProperty(name = "discovery.catalogue.rooms", havingValue = "true")
  ProviderRooms providerRooms(
      SearchExchange exchange,
      ObjectProvider<CompatibleRoute> route,
      @Value("${discovery.catalogue.testing-markets:false}") boolean testingMarkets) {
    return new ProviderRooms(
        exchange::rooms,
        testingMarkets,
        shape -> {
          var verified = route.getIfAvailable();
          return verified == null ? null : verified.verifiedRevision(shape);
        });
  }

  @Bean
  @ConditionalOnProperty(name = "discovery.catalogue.full-text", havingValue = "true")
  SearchProviders.FullText rankedSearch(SearchExchange exchange) {
    var provider = new ProviderCatalogue(exchange::ranked);
    return provider::ranked;
  }

  @Bean
  @ConditionalOnProperty(name = "discovery.catalogue.enabled", havingValue = "true")
  ProviderCatalogue providerCatalogue(SearchExchange exchange) {
    return new ProviderCatalogue(exchange);
  }

  @Bean
  @org.springframework.context.annotation.Scope("prototype")
  @ConditionalOnProperty(name = "discovery.catalogue.pms", havingValue = "true")
  PmsGateway pmsGateway(SearchExchange exchange) {
    return new PmsGateway(exchange::pms);
  }

  private static void requireSecure(Map<String, Object> config) {
    if (!"SASL_SSL".equals(config.get("security.protocol"))
        || !"https"
            .equalsIgnoreCase(
                String.valueOf(
                    config.getOrDefault("ssl.endpoint.identification.algorithm", "https"))))
      throw new IllegalStateException(
          "Search requires authenticated TLS and hostname verification");
  }
}
