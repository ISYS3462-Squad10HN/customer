package io.roomscanner.customer.reviews.adapters.in.kafka;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.core.KafkaTemplate;

/** The input offset can commit only after the fixed reply is broker-acknowledged. */
public final class PublicReviewFeedKafkaListener {
  public static final String LISTENER_ID = "local-provider-public-reviews";
  private final PublicReviewFeedKafkaAdapter adapter;
  private final KafkaTemplate<String, byte[]> replies;
  private final AtomicLong rejected = new AtomicLong();

  PublicReviewFeedKafkaListener(
      PublicReviewFeedKafkaAdapter adapter, KafkaTemplate<String, byte[]> replies) {
    this.adapter = adapter;
    this.replies = replies;
  }

  @KafkaListener(
      id = LISTENER_ID,
      topics = PublicReviewFeedKafkaAdapter.REQUEST_TOPIC,
      groupId = "${reviews.public-feed.kafka.group-id}",
      containerFactory = "publicReviewFeedListenerFactory")
  public void receive(ConsumerRecord<String, byte[]> request) {
    requireActive();
    var reply = adapter.reply(request);
    requireActive();
    if (reply.isEmpty()) {
      rejected.incrementAndGet();
      return;
    }
    try {
      replies.send(reply.orElseThrow()).get(15, TimeUnit.SECONDS);
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("Public review reply delivery interrupted");
    } catch (Exception unavailable) {
      throw new IllegalStateException("Public review reply delivery unavailable");
    }
  }

  public long rejectedRequests() {
    return rejected.get();
  }

  private static void requireActive() {
    if (Thread.currentThread().isInterrupted())
      throw new IllegalStateException("Public review request interrupted");
  }
}
