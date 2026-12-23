package io.roomscanner.customer.discovery.adapters.out.kafka;

import java.time.Duration;
import java.util.*;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.common.TopicPartition;
import org.springframework.context.event.EventListener;
import org.springframework.kafka.event.ConsumerStoppedEvent;
import org.springframework.kafka.listener.ConsumerAwareRebalanceListener;

/** One consumer per replica must see every partition of each subscribed reply topic. */
final class ReplyAssignment implements ConsumerAwareRebalanceListener {
  private volatile Set<String> ready = Set.of();

  boolean ready(String topic) {
    return ready.contains(topic);
  }

  @Override
  public void onPartitionsAssigned(Consumer<?, ?> consumer, Collection<TopicPartition> added) {
    ready = Set.of();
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
  }

  @Override
  public void onPartitionsRevokedBeforeCommit(
      Consumer<?, ?> consumer, Collection<TopicPartition> partitions) {
    ready = Set.of();
  }

  @Override
  public void onPartitionsLost(Consumer<?, ?> consumer, Collection<TopicPartition> partitions) {
    ready = Set.of();
  }

  @EventListener
  public void stopped(ConsumerStoppedEvent event) {
    ready = Set.of();
  }
}
