package io.roomscanner.customer.discovery.fixtures;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.CommonClientConfigs;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.common.config.SaslConfigs;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.kafka.autoconfigure.KafkaConfigBuilder;
import org.springframework.boot.kafka.autoconfigure.KafkaProperties;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.kafka.core.DefaultKafkaConsumerFactory;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.ConcurrentMessageListenerContainer;
import org.springframework.kafka.listener.ContainerProperties;
import org.springframework.kafka.listener.MessageListener;

/** Runs the synthetic provider beside Discovery with its own broker login. */
@TestConfiguration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "discovery.catalogue.enabled", havingValue = "true")
class FixtureProviderPortalConfiguration {
  static final String USER = "pp-fixture";

  @Bean
  FixtureProviderPortal fixtureAnswers(
      @Value("${discovery.catalogue.rooms:false}") boolean roomsOverKafka,
      @Value("${fixture.outage-market:}") String outageMarket,
      @Value("${fixture.retry-market:}") String retryMarket,
      @Value("${fixture.events:false}") boolean suggestsForEvents) {
    return new FixtureProviderPortal(
        FixtureDiscoveryApplication.syntheticCatalogue(outageMarket, retryMarket),
        roomsOverKafka,
        suggestsForEvents);
  }

  @Bean
  ConcurrentMessageListenerContainer<String, byte[]> fixtureProviderPortal(
      FixtureProviderPortal portal,
      KafkaProperties properties,
      @Value("${fixture.provider-kafka-password:}") String password) {
    var producers =
        new DefaultKafkaProducerFactory<>(
            withOwnLogin(KafkaConfigBuilder.of(properties).producer().build(), password),
            new StringSerializer(),
            new ByteArraySerializer());
    var replies = new KafkaTemplate<>(producers);

    var consumer = withOwnLogin(KafkaConfigBuilder.of(properties).consumer().build(), password);
    consumer.put(ConsumerConfig.ALLOW_AUTO_CREATE_TOPICS_CONFIG, false);
    // CP has already timed out on a request older than this group.
    consumer.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "latest");
    var container = new ContainerProperties(portal.requestTopics());
    container.setGroupId("roomscanner.pp.fixture");
    container.setMissingTopicsFatal(true);
    container.setMessageListener(
        (MessageListener<String, byte[]>)
            request -> {
              var reply = portal.answer(request);
              if (reply == null) return;
              for (var delay : portal.sendAfter(request)) {
                // Waiting on another thread keeps the next request from waiting too.
                CompletableFuture.delayedExecutor(delay.toMillis(), TimeUnit.MILLISECONDS)
                    .execute(() -> replies.send(reply));
              }
            });
    return new ConcurrentMessageListenerContainer<>(
        new DefaultKafkaConsumerFactory<>(
            consumer, new StringDeserializer(), new ByteArrayDeserializer()),
        container) {
      @Override
      public void destroy() {
        super.destroy();
        producers.destroy();
      }
    };
  }

  /** Discovery may never produce provider replies, so its own login must not be reused here. */
  private static Map<String, Object> withOwnLogin(Map<String, Object> config, String password) {
    if (!password.matches("[A-Za-z0-9_-]{16,}"))
      throw new IllegalStateException(
          "The provider fixture needs its own Kafka password: at least 16 letters, digits, - or _");
    var own = new HashMap<>(config);
    own.put(CommonClientConfigs.CLIENT_ID_CONFIG, USER);
    own.put(
        SaslConfigs.SASL_JAAS_CONFIG,
        "org.apache.kafka.common.security.scram.ScramLoginModule required username=\"%s\" password=\"%s\";"
            .formatted(USER, password));
    return own;
  }
}
