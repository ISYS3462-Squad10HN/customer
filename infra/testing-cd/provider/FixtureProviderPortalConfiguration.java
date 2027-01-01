package io.roomscanner.customer.discovery.fixtures;

import java.time.Clock;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import org.apache.kafka.clients.CommonClientConfigs;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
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
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.core.DefaultKafkaConsumerFactory;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.ConcurrentMessageListenerContainer;
import org.springframework.kafka.listener.ContainerProperties;
import org.springframework.kafka.listener.MessageListener;
import org.springframework.kafka.support.ProducerListener;

/** Runs the synthetic provider beside Discovery with its own broker login. */
@TestConfiguration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "discovery.catalogue.enabled", havingValue = "true")
@ConditionalOnProperty(
    name = "fixture.provider.mode",
    havingValue = "offline",
    matchIfMissing = true)
class FixtureProviderPortalConfiguration {
  static final String USER = "pp-fixture";

  @Bean
  ConcurrentMessageListenerContainer<String, byte[]> fixtureProviderPortal(
      KafkaProperties properties,
      @Value("${fixture.provider-kafka-password:}") String password,
      @Value("${fixture.outage-market:}") String outageMarket,
      @Value("${fixture.retry-market:}") String retryMarket,
      @Value("${fixture.events:false}") boolean suggestsForEvents) {
    var portal =
        new FixtureProviderPortal(
            TestingCatalogue.syntheticCatalogue(outageMarket, retryMarket), suggestsForEvents);
    return listen(portal, properties, USER, password, "roomscanner.pp.fixture");
  }

  /** Lets a stand-in answer its request topics with its own broker login. */
  static ConcurrentMessageListenerContainer<String, byte[]> listen(
      FixtureResponder partner,
      KafkaProperties properties,
      String user,
      String password,
      String group) {
    var producers = producers(properties, user, password);
    var replies = new KafkaTemplate<>(producers);
    return listen(
        partner.requestTopics(),
        request -> {
          var reply = partner.answer(request);
          if (reply == null) return;
          for (var delay : partner.sendAfter(request)) {
            // Waiting on another thread keeps the next request from waiting too.
            CompletableFuture.delayedExecutor(delay.toMillis(), TimeUnit.MILLISECONDS)
                .execute(() -> replies.send(reply));
          }
        },
        producers,
        properties,
        user,
        password,
        group);
  }

  private static DefaultKafkaProducerFactory<String, byte[]> producers(
      KafkaProperties properties, String user, String password) {
    return new DefaultKafkaProducerFactory<>(
        withOwnLogin(KafkaConfigBuilder.of(properties).producer().build(), user, password),
        new StringSerializer(),
        new ByteArraySerializer());
  }

  private static ConcurrentMessageListenerContainer<String, byte[]> listen(
      String[] topics,
      MessageListener<String, byte[]> listener,
      DefaultKafkaProducerFactory<String, byte[]> producers,
      KafkaProperties properties,
      String user,
      String password,
      String group) {
    var consumer =
        withOwnLogin(KafkaConfigBuilder.of(properties).consumer().build(), user, password);
    consumer.put(ConsumerConfig.ALLOW_AUTO_CREATE_TOPICS_CONFIG, false);
    // CP has already timed out on a request older than this group.
    consumer.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "latest");
    var container = new ContainerProperties(topics);
    container.setGroupId(group);
    container.setMissingTopicsFatal(true);
    container.setMessageListener(listener);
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

  /** Off by default: the hotel owner's page. CP needs its own payout account switch too. */
  @Configuration(proxyBeanMethods = false)
  @ConditionalOnProperty(name = "fixture.payouts", havingValue = "true")
  static class Payouts {
    private static final Duration CP_LIMIT = Duration.ofSeconds(10);

    @Bean
    DefaultKafkaProducerFactory<String, byte[]> fixturePayoutProducers(
        KafkaProperties properties, @Value("${fixture.provider-kafka-password:}") String password) {
      return producers(properties, USER, password);
    }

    @Bean
    FixturePayoutAccounts fixturePayoutAccounts(
        DefaultKafkaProducerFactory<String, byte[]> fixturePayoutProducers) {
      var requests = new KafkaTemplate<>(fixturePayoutProducers);
      // The default listener logs a failed message with its content.
      requests.setProducerListener(new ProducerListener<>() {});
      return new FixturePayoutAccounts(requests::send, Clock.systemUTC(), CP_LIMIT);
    }

    @Bean
    ConcurrentMessageListenerContainer<String, byte[]> fixturePayoutReplies(
        FixturePayoutAccounts accounts,
        DefaultKafkaProducerFactory<String, byte[]> fixturePayoutProducers,
        KafkaProperties properties,
        @Value("${fixture.provider-kafka-password:}") String password) {
      return listen(
          new String[] {FixturePayoutAccounts.REPLY},
          accounts::receive,
          fixturePayoutProducers,
          properties,
          USER,
          password,
          "roomscanner.pp.fixture.payouts");
    }

    @Bean(initMethod = "start", destroyMethod = "stop")
    FixturePayoutPage fixturePayoutPage(
        FixturePayoutAccounts accounts, @Value("${fixture.payout-port:8090}") int port) {
      return new FixturePayoutPage(accounts, port);
    }
  }

  /** Off by default: Commerce uses these topics only once its own provider link is switched on. */
  @Bean
  @ConditionalOnProperty(name = "fixture.bookings", havingValue = "true")
  FixtureBookingLink fixtureBookings(
      KafkaProperties properties,
      @Value("${fixture.provider-kafka-password:}") String password,
      @Value("${fixture.pp-usd-quote-cutover:false}") boolean mayInitialize) {
    var currencyEpoch = new FixtureQuoteCutover.Session();
    return bookingLink(
        () -> new FixtureBookings(currencyEpoch, mayInitialize), properties, USER, password);
  }

  /** Lets a stand-in keep bookings with its own broker login. */
  static FixtureBookingLink bookingLink(
      Supplier<FixtureBookingPartner> partners,
      KafkaProperties properties,
      String user,
      String password) {
    var consumer =
        withOwnLogin(KafkaConfigBuilder.of(properties).consumer().build(), user, password);
    consumer.remove(ConsumerConfig.GROUP_ID_CONFIG);
    consumer.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, false);
    consumer.put(ConsumerConfig.ALLOW_AUTO_CREATE_TOPICS_CONFIG, false);
    // Old messages may expire while they are being read again.
    consumer.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
    var producer =
        withOwnLogin(KafkaConfigBuilder.of(properties).producer().build(), user, password);
    // A missing topic is reported after ten seconds instead of a minute.
    producer.put(ProducerConfig.MAX_BLOCK_MS_CONFIG, 10_000);
    return new FixtureBookingLink(
        partners,
        () -> new KafkaConsumer<>(consumer, new StringDeserializer(), new ByteArrayDeserializer()),
        new KafkaProducer<>(producer, new StringSerializer(), new ByteArraySerializer()),
        Clock.systemUTC(),
        Duration.ofSeconds(10));
  }

  /** Discovery may never produce provider replies, so its own login must not be reused here. */
  private static Map<String, Object> withOwnLogin(
      Map<String, Object> config, String user, String password) {
    if (!password.matches("[A-Za-z0-9_-]{16,}"))
      throw new IllegalStateException(
          user + " needs its own Kafka password: at least 16 letters, digits, - or _");
    var own = new HashMap<>(config);
    own.put(CommonClientConfigs.CLIENT_ID_CONFIG, user);
    own.put(
        SaslConfigs.SASL_JAAS_CONFIG,
        "org.apache.kafka.common.security.scram.ScramLoginModule required username=\"%s\" password=\"%s\";"
            .formatted(user, password));
    return own;
  }
}
