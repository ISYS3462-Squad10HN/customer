package io.roomscanner.customer.reviews.adapters.in.kafka;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import io.roomscanner.customer.reviews.adapters.in.kafka.PublicReviewFeedKafkaConfiguration.ProviderGrants;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.junit.jupiter.api.Test;
import org.springframework.boot.kafka.autoconfigure.KafkaProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.data.redis.core.StringRedisTemplate;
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
            "reviews.public-feed.kafka.cursor-ttl=PT1M",
            "reviews.public-feed.kafka.max-reply-bytes=1024")
        .run(
            failed -> {
              assertNotNull(failed.getStartupFailure());
              assertTrue(failed.getStartupFailure().getMessage().contains("ProviderGrants"));
            });

    var configuration = new PublicReviewFeedKafkaConfiguration();
    var producer = configuration.publicReviewFeedProducerFactory(secureProperties());
    try {
      assertNotNull(
          configuration.publicReviewFeedKafkaListener(
              new ProviderGrants(Map.of()),
              mock(StringRedisTemplate.class),
              Duration.ofMinutes(1),
              1024,
              producer));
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
