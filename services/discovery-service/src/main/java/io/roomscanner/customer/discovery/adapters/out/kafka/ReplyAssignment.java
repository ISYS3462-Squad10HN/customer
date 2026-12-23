package io.roomscanner.customer.discovery.adapters.out.kafka;

import java.time.Duration;
import java.util.*;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.TopicPartition;
import org.springframework.context.event.EventListener;
import org.springframework.kafka.event.ConsumerStoppedEvent;
import org.springframework.kafka.listener.ConsumerAwareRebalanceListener;
import org.springframework.kafka.listener.RecordInterceptor;

/** One consumer per replica must see every partition of each subscribed reply topic. */
final class ReplyAssignment
    implements ConsumerAwareRebalanceListener, RecordInterceptor<String, byte[]> {
  // Spring invokes setupThreadState on the consumer thread before each poll, even when idle.
  private Consumer<?, ?> retry;
  private long retryAt;
  private final java.util.function.LongSupplier clock;

  ReplyAssignment() {
    this(System::nanoTime);
  }

  ReplyAssignment(java.util.function.LongSupplier clock) {
    this.clock = clock;
  }

  @Override
  public ConsumerRecord<String, byte[]> intercept(
      ConsumerRecord<String, byte[]> record, Consumer<String, byte[]> consumer) {
    return record;
  }

  @Override
  public void setupThreadState(Consumer<?, ?> consumer) {
    if (retry == consumer && clock.getAsLong() - retryAt >= 0) refresh(consumer);
  }

  private void clear() {
    retry = null;
    ready = Set.of();
  }

  private volatile Set<String> ready = Set.of();

  boolean ready(String topic) {
    return ready.contains(topic);
  }

  @Override
  public void onPartitionsAssigned(Consumer<?, ?> consumer, Collection<TopicPartition> added) {
    refresh(consumer);
  }

  private void refresh(Consumer<?, ?> consumer) {
    clear();
    try {
      Set<String> complete = new HashSet<>();
      var assigned = consumer.assignment();
      for (var partition : assigned) {
        // Resolve latest before any request can be sent, including on a freshly created group.
        consumer.position(partition, Duration.ofSeconds(2));
        complete.add(partition.topic());
      }
      complete.removeIf(
          topic ->
              consumer.partitionsFor(topic, Duration.ofSeconds(2)).size()
                  != assigned.stream().filter(p -> p.topic().equals(topic)).count());
      ready = Set.copyOf(complete);
    } catch (org.apache.kafka.common.errors.TimeoutException unavailable) {
      // The next poll must still run. Never wait or retry in the rebalance callback.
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
    clear();
  }
}
