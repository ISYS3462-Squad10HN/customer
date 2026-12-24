package io.roomscanner.customer.commerce.adapters.out.kafka;

import java.time.Duration;
import java.util.Collection;
import java.util.HashSet;
import java.util.function.LongSupplier;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.errors.TimeoutException;
import org.springframework.context.event.EventListener;
import org.springframework.kafka.event.ConsumerStoppedEvent;
import org.springframework.kafka.listener.ConsumerAwareRebalanceListener;
import org.springframework.kafka.listener.MessageListenerContainer;
import org.springframework.kafka.listener.RecordInterceptor;

/** A replica can quote only after its own reply consumer has every partition and a position. */
final class ProviderQuoteAssignment
    implements ConsumerAwareRebalanceListener, RecordInterceptor<String, byte[]> {
  static final String LISTENER_ID = "provider-quote-replies";
  private final LongSupplier clock;
  // Only the quote consumer thread does metadata work. A token identifies one uninterrupted
  // assignment.
  private volatile Object ready;
  private Consumer<?, ?> retry;
  private long retryAt;

  ProviderQuoteAssignment() {
    this(System::nanoTime);
  }

  ProviderQuoteAssignment(LongSupplier clock) {
    this.clock = clock;
  }

  Object token() {
    return ready;
  }

  boolean ready() {
    return token() != null;
  }

  @Override
  public ConsumerRecord<String, byte[]> intercept(
      ConsumerRecord<String, byte[]> record, Consumer<String, byte[]> consumer) {
    return record;
  }

  @Override
  public void setupThreadState(Consumer<?, ?> consumer) {
    // Spring calls this on the consumer thread before poll, even when no records arrive.
    if (retry == consumer && clock.getAsLong() - retryAt >= 0) refresh(consumer);
  }

  @Override
  public void onPartitionsAssigned(Consumer<?, ?> consumer, Collection<TopicPartition> added) {
    refresh(consumer);
  }

  private void refresh(Consumer<?, ?> consumer) {
    clear();
    try {
      var assigned = consumer.assignment();
      var expected = new HashSet<TopicPartition>();
      for (var partition :
          consumer.partitionsFor(ProviderMessages.QUOTE_REPLY, Duration.ofSeconds(2)))
        expected.add(new TopicPartition(partition.topic(), partition.partition()));
      if (expected.isEmpty() || !assigned.equals(expected)) return;
      // latest must be resolved before publishing the first request of a fresh consumer group.
      for (var partition : assigned) consumer.position(partition, Duration.ofSeconds(2));
      ready = new Object();
    } catch (TimeoutException unavailable) {
      // Retry on a later poll, never by sleeping or looping in a rebalance callback.
      retryAt = clock.getAsLong() + Duration.ofSeconds(1).toNanos();
      retry = consumer;
    }
  }

  @Override
  public void onPartitionsRevokedBeforeCommit(
      Consumer<?, ?> consumer, Collection<TopicPartition> partitions) {
    clear();
  }

  @Override
  public void onPartitionsLost(Consumer<?, ?> consumer, Collection<TopicPartition> partitions) {
    clear();
  }

  @EventListener
  public void stopped(ConsumerStoppedEvent event) {
    // The same application has independent decision and local-relay listeners.
    var source = event.getSource(MessageListenerContainer.class);
    if (LISTENER_ID.equals(source.getMainListenerId())
        || LISTENER_ID.equals(source.getListenerId())) clear();
  }

  private void clear() {
    ready = null;
    retry = null;
  }
}
