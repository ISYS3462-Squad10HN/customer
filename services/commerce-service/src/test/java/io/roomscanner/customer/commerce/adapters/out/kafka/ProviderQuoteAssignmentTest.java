package io.roomscanner.customer.commerce.adapters.out.kafka;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.common.Node;
import org.apache.kafka.common.PartitionInfo;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.errors.TimeoutException;
import org.junit.jupiter.api.Test;
import org.springframework.kafka.event.ConsumerStoppedEvent;
import org.springframework.kafka.listener.MessageListenerContainer;

class ProviderQuoteAssignmentTest {
  private static final String TOPIC = ProviderMessages.QUOTE_REPLY;
  private static final TopicPartition FIRST = new TopicPartition(TOPIC, 0);
  private static final TopicPartition SECOND = new TopicPartition(TOPIC, 1);

  @SuppressWarnings("unchecked")
  private static Consumer<String, byte[]> consumer(Set<TopicPartition> assigned) {
    Consumer<String, byte[]> consumer = mock(Consumer.class);
    when(consumer.assignment()).thenReturn(assigned);
    when(consumer.partitionsFor(eq(TOPIC), any(Duration.class)))
        .thenReturn(
            List.of(
                new PartitionInfo(TOPIC, 0, null, new Node[0], new Node[0]),
                new PartitionInfo(TOPIC, 1, null, new Node[0], new Node[0])));
    return consumer;
  }

  @Test
  void twoIndependentReplicasRequireAllPositionsAndHaveIndependentTokens() {
    var first = new ProviderQuoteAssignment();
    var second = new ProviderQuoteAssignment();
    var one = consumer(Set.of(FIRST, SECOND));
    var two = consumer(Set.of(FIRST, SECOND));
    assertThat(first.ready()).isFalse();
    assertThat(second.ready()).isFalse();

    first.onPartitionsAssigned(one, Set.of(FIRST, SECOND));
    verify(one).position(FIRST, Duration.ofSeconds(2));
    verify(one).position(SECOND, Duration.ofSeconds(2));
    assertThat(first.ready()).isTrue();
    assertThat(second.ready()).isFalse();

    second.onPartitionsAssigned(two, Set.of(FIRST, SECOND));
    assertThat(second.ready()).isTrue();
    assertThat(first.token()).isNotSameAs(second.token());
    Object original = first.token();
    first.onPartitionsRevokedBeforeCommit(one, Set.of(FIRST));
    assertThat(first.ready()).isFalse();
    assertThat(second.ready()).isTrue();
    first.onPartitionsAssigned(one, Set.of(FIRST));
    assertThat(first.token()).isNotSameAs(original);
    first.onPartitionsLost(one, Set.of(SECOND));
    assertThat(first.ready()).isFalse();
  }

  @Test
  void partialAssignmentNeverOpensTheGate() {
    var assignment = new ProviderQuoteAssignment();
    var consumer = consumer(Set.of(FIRST));

    assignment.onPartitionsAssigned(consumer, Set.of(FIRST));

    assertThat(assignment.ready()).isFalse();
  }

  @Test
  void timedOutPositionRetriesOnTheConsumerPollWithoutAnotherRebalance() {
    var clock = new AtomicLong();
    var assignment = new ProviderQuoteAssignment(clock::get);
    var consumer = consumer(Set.of(FIRST, SECOND));
    when(consumer.position(FIRST, Duration.ofSeconds(2)))
        .thenThrow(new TimeoutException("metadata"))
        .thenReturn(0L);

    assignment.onPartitionsAssigned(consumer, Set.of(FIRST, SECOND));
    assertThat(assignment.ready()).isFalse();
    assignment.setupThreadState(consumer);
    verify(consumer, times(1)).position(FIRST, Duration.ofSeconds(2));

    clock.addAndGet(Duration.ofSeconds(1).toNanos());
    assignment.setupThreadState(consumer);
    assertThat(assignment.ready()).isTrue();
    verify(consumer, times(2)).position(FIRST, Duration.ofSeconds(2));
  }

  @Test
  void aLostAssignmentCancelsRetryAndUnrelatedConsumerStopDoesNotInvalidateQuoteConsumer() {
    var clock = new AtomicLong();
    var assignment = new ProviderQuoteAssignment(clock::get);
    var consumer = consumer(Set.of(FIRST, SECOND));
    when(consumer.position(FIRST, Duration.ofSeconds(2)))
        .thenThrow(new TimeoutException("metadata"))
        .thenReturn(0L);
    assignment.onPartitionsAssigned(consumer, Set.of(FIRST, SECOND));
    assignment.onPartitionsLost(consumer, Set.of(FIRST, SECOND));
    clock.addAndGet(Duration.ofSeconds(1).toNanos());
    assignment.setupThreadState(consumer);
    assertThat(assignment.ready()).isFalse();
    verify(consumer, times(1)).position(FIRST, Duration.ofSeconds(2));

    assignment.onPartitionsAssigned(consumer, Set.of(FIRST, SECOND));
    var other = mock(MessageListenerContainer.class);
    when(other.getListenerId()).thenReturn("provider-decisions");
    assignment.stopped(new ConsumerStoppedEvent(other, other, ConsumerStoppedEvent.Reason.NORMAL));
    assertThat(assignment.ready()).isTrue();
    var quote = mock(MessageListenerContainer.class);
    when(quote.getMainListenerId()).thenReturn(ProviderQuoteAssignment.LISTENER_ID);
    assignment.stopped(new ConsumerStoppedEvent(quote, quote, ConsumerStoppedEvent.Reason.NORMAL));
    assertThat(assignment.ready()).isFalse();
  }
}
