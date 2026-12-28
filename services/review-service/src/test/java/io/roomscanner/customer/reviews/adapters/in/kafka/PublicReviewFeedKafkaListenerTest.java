package io.roomscanner.customer.reviews.adapters.in.kafka;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import io.roomscanner.customer.reviews.adapters.in.kafka.PublicReviewFeedKafkaConfiguration.ProviderGrants;
import io.roomscanner.customer.reviews.application.ProviderRatingService;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.kafka.autoconfigure.KafkaAutoConfiguration;
import org.springframework.boot.kafka.autoconfigure.KafkaProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;

class PublicReviewFeedKafkaListenerTest {
  @SuppressWarnings("unchecked")
  private final KafkaTemplate<String, byte[]> replies = mock(KafkaTemplate.class);

  private final PublicReviewFeedKafkaAdapter adapter = mock(PublicReviewFeedKafkaAdapter.class);
  private final PublicReviewFeedKafkaListener listener =
      new PublicReviewFeedKafkaListener(adapter, replies);
  private final ConsumerRecord<String, byte[]> request =
      new ConsumerRecord<>(PublicReviewFeedKafkaAdapter.REQUEST_TOPIC, 0, 0L, "synthetic", null);
  private final ProducerRecord<String, byte[]> response =
      new ProducerRecord<>(PublicReviewFeedKafkaAdapter.REPLY_TOPIC, "synthetic", new byte[0]);

  @Test
  void waitsForBrokerAcknowledgmentBeforeReturning() throws Exception {
    @SuppressWarnings("unchecked")
    CompletableFuture<SendResult<String, byte[]>> ack = mock(CompletableFuture.class);
    when(adapter.reply(request)).thenReturn(Optional.of(response));
    when(replies.send(response)).thenReturn(ack);
    listener.receive(request);
    verify(ack).get(15, TimeUnit.SECONDS);
  }

  @Test
  void failedDeliveryPropagatesToTheStoppingHandler() {
    when(adapter.reply(request)).thenReturn(Optional.of(response));
    when(replies.send(response))
        .thenReturn(CompletableFuture.failedFuture(new IllegalStateException("synthetic failure")));
    assertThrows(IllegalStateException.class, () -> listener.receive(request));
    assertEquals(0, listener.rejectedRequests());
  }

  @Test
  void interruptedInputIsNotAcknowledgedOrPublished() {
    Thread.currentThread().interrupt();
    try {
      assertThrows(IllegalStateException.class, () -> listener.receive(request));
      assertTrue(Thread.currentThread().isInterrupted());
      verifyNoInteractions(adapter, replies);
    } finally {
      Thread.interrupted();
    }
  }

  @Test
  void malformedInputIsRejectedWithoutAReply() {
    when(adapter.reply(request)).thenReturn(Optional.empty());
    listener.receive(request);
    verifyNoInteractions(replies);
    assertEquals(1, listener.rejectedRequests());
  }

  @Test
  void runtimeIsOptInAndNeedsAnExplicitGrantBinding() {
    var context =
        new ApplicationContextRunner()
            .withUserConfiguration(PublicReviewFeedKafkaConfiguration.class);
    context.run(started -> assertFalse(started.containsBean("publicReviewFeedKafkaListener")));
    context
        .withBean(KafkaProperties.class, this::secureProperties)
        .withBean(StringRedisTemplate.class, () -> mock(StringRedisTemplate.class))
        .withPropertyValues(
            "reviews.public-feed.kafka.enabled=true",
            "reviews.public-feed.kafka.group-id=synthetic-public-reviews",
            "reviews.public-feed.kafka.max-request-bytes=65536",
            "reviews.public-feed.kafka.cursor-ttl=PT1M",
            "reviews.public-feed.kafka.max-reply-bytes="
                + PublicReviewFeedKafkaAdapter.MIN_REPLY_BYTES)
        .run(
            failed -> {
              assertNotNull(failed.getStartupFailure());
              assertTrue(failed.getStartupFailure().getMessage().contains("ProviderGrants"));
            });
  }

  @Test
  void enabledFeedAndStatisticsRegisterIndependentListeners() {
    new ApplicationContextRunner()
        .withConfiguration(AutoConfigurations.of(KafkaAutoConfiguration.class))
        .withUserConfiguration(
            PublicReviewFeedKafkaConfiguration.class, RatingKafkaConfiguration.class)
        .withBean(StringRedisTemplate.class, () -> mock(StringRedisTemplate.class))
        .withBean(ProviderRatingService.class, () -> mock(ProviderRatingService.class))
        .withBean(ProviderGrants.class, () -> new ProviderGrants(Map.of()))
        .withInitializer(
            context ->
                context
                    .getBeanFactory()
                    .addBeanPostProcessor(
                        new BeanPostProcessor() {
                          @Override
                          public Object postProcessAfterInitialization(
                              Object bean, String beanName) {
                            if (bean
                                instanceof ConcurrentKafkaListenerContainerFactory<?, ?> factory) {
                              factory.setAutoStartup(false);
                            }
                            return bean;
                          }
                        }))
        .withPropertyValues(
            "spring.kafka.properties.security.protocol=SASL_SSL",
            "reviews.ratings.kafka.enabled=true",
            "reviews.ratings.kafka.group-id=fixture-statistics",
            "reviews.public-feed.kafka.enabled=true",
            "reviews.public-feed.kafka.group-id=fixture-public-reviews",
            "reviews.public-feed.kafka.max-request-bytes=65536",
            "reviews.public-feed.kafka.cursor-ttl=PT1M",
            "reviews.public-feed.kafka.max-reply-bytes="
                + PublicReviewFeedKafkaAdapter.MIN_REPLY_BYTES)
        .run(
            context -> {
              if (context.getStartupFailure() != null) {
                fail("Enabled listener configuration failed", context.getStartupFailure());
              }
              var registry = context.getBean(KafkaListenerEndpointRegistry.class);
              var feed = registry.getListenerContainer(PublicReviewFeedKafkaListener.LISTENER_ID);
              var statistics = registry.getListenerContainer(RatingKafkaListener.LISTENER_ID);
              assertNotNull(feed);
              assertNotNull(statistics);
              assertArrayEquals(
                  new String[] {PublicReviewFeedKafkaAdapter.REQUEST_TOPIC},
                  feed.getContainerProperties().getTopics());
              assertArrayEquals(
                  new String[] {RatingKafkaAdapter.REQUEST_TOPIC},
                  statistics.getContainerProperties().getTopics());
              assertEquals("fixture-public-reviews", feed.getGroupId());
              assertEquals("fixture-statistics", statistics.getGroupId());
            });
  }

  @Test
  void cannotEnableAReplyBudgetWithoutProducerFramingHeadroom() {
    var properties = secureProperties();
    properties.getProperties().put("max.request.size", "1048576");
    var config = new PublicReviewFeedKafkaConfiguration();
    var producer = config.publicReviewFeedProducerFactory(properties);
    var grants = new ProviderGrants(Map.of());
    var redis = mock(StringRedisTemplate.class);
    try {
      assertNotNull(
          config.publicReviewFeedKafkaListener(grants, redis, "PT1M", 65536, 1047552, producer));
      assertThrows(
          IllegalArgumentException.class,
          () ->
              config.publicReviewFeedKafkaListener(
                  grants, redis, "PT1M", 65536, 1047553, producer));
    } finally {
      producer.destroy();
    }
  }

  private KafkaProperties secureProperties() {
    var properties = new KafkaProperties();
    properties.getProperties().put("security.protocol", "SASL_SSL");
    return properties;
  }
}
