package io.roomscanner.customer.reviews.adapters.in.kafka;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.core.KafkaTemplate;

/**
 * Return normally only after the reply is broker-acknowledged; the container then commits input.
 */
public final class RatingKafkaListener {
  public static final String LISTENER_ID = "local-provider-ratings";
  private final RatingKafkaAdapter adapter;
  private final KafkaTemplate<String, byte[]> replies;
  private final AtomicLong rejected = new AtomicLong();

  public RatingKafkaListener(RatingKafkaAdapter adapter, KafkaTemplate<String, byte[]> replies) {
    this.adapter = adapter;
    this.replies = replies;
  }

  @KafkaListener(
      id = LISTENER_ID,
      topics = RatingKafkaAdapter.REQUEST_TOPIC,
      groupId = "${reviews.ratings.kafka.group-id}",
      containerFactory = "ratingListenerFactory")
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
      throw new IllegalStateException("Rating reply delivery interrupted");
    } catch (Exception unavailable) {
      throw new IllegalStateException("Rating reply delivery unavailable");
    }
  }

  public long rejectedRequests() {
    return rejected.get();
  }

  private static void requireActive() {
    if (Thread.currentThread().isInterrupted())
      throw new IllegalStateException("Rating request interrupted");
  }
}
