package io.roomscanner.customer.reviews.adapters.in.kafka;

import static io.roomscanner.customer.reviews.adapters.in.kafka.ReviewEvidenceRecordTest.CONFIRMED;
import static io.roomscanner.customer.reviews.adapters.in.kafka.ReviewEvidenceRecordTest.record;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import io.roomscanner.customer.reviews.domain.BookingEligibilityEvidence;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecords;
import org.apache.kafka.common.Node;
import org.apache.kafka.common.PartitionInfo;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.errors.TimeoutException;
import org.junit.jupiter.api.Test;

class ReviewEvidenceReplayTest {
  private static final String TOPIC = ReviewEvidenceRecord.TOPIC;
  private static final TopicPartition P0 = new TopicPartition(TOPIC, 0);
  private static final TopicPartition P1 = new TopicPartition(TOPIC, 1);
  private static final TopicPartition P2 = new TopicPartition(TOPIC, 2);
  private static final Instant NOW = Instant.parse("2026-12-31T00:00:00Z");
  private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

  @Test
  void requiresARecentOwnerReceiptWithEveryPartitionAndNoDuplicate() {
    assertEquals(
        Map.of(P0, 3L, P1, 4L, P2, 6L),
        ReviewEvidenceReplayReceipt.parse(NOW.toString(), "0:2,1:3,2:5", "0:3,1:4,2:6", CLOCK)
            .endOffsets());
    for (String offsets :
        List.of("", "0:3,2:6", "0:3,0:4,2:6", "0:3,1:4,2:-1", "0:3,1:4,3:6", "0:3,1:4,2:6,"))
      assertThrows(
          IllegalArgumentException.class,
          () -> ReviewEvidenceReplayReceipt.parse(NOW.toString(), "0:2,1:3,2:5", offsets, CLOCK));
    for (String start :
        List.of("", NOW.minus(Duration.ofHours(23)).toString(), NOW.plusSeconds(1).toString()))
      assertThrows(
          IllegalArgumentException.class,
          () -> ReviewEvidenceReplayReceipt.parse(start, "0:2,1:3,2:5", "0:3,1:4,2:6", CLOCK));
  }

  @Test
  void readinessWaitsForEveryPartitionAndForCommittedRecordProcessing() {
    var stored = new ArrayList<BookingEligibilityEvidence>();
    var nanos = new AtomicLong();
    var replay = replay(stored::add, nanos);
    var broker = broker();
    replay.initialize(broker);
    verify(broker).seek(P0, 1);
    verify(broker).seek(P1, 0);
    verify(broker).seek(P2, 2);
    assertFalse(replay.available());
    when(broker.poll(any(Duration.class)))
        .thenReturn(new ConsumerRecords<>(Map.of(P0, List.of(record(0, 1, CONFIRMED))), Map.of()));
    when(broker.position(eq(P2), any(Duration.class))).thenReturn(2L);
    replay.step(broker);
    assertEquals(1, stored.size());
    assertFalse(replay.available());
    when(broker.poll(any(Duration.class)))
        .thenReturn(
            new ConsumerRecords<>(
                Map.of(
                    P2,
                    List.of(
                        record(
                            2,
                            2,
                            CONFIRMED.replace("\"appliedRevision\":3", "\"appliedRevision\":4")))),
                Map.of()));
    when(broker.position(eq(P2), any(Duration.class))).thenReturn(3L);
    replay.step(broker);
    assertEquals(
        List.of(3L, 4L), stored.stream().map(BookingEligibilityEvidence::appliedRevision).toList());
    assertTrue(replay.available());
    nanos.addAndGet(Duration.ofSeconds(5).toNanos());
    assertFalse(replay.available());
  }

  @Test
  void databaseAndBrokerFailuresImmediatelyCloseTheGate() {
    var reject = new java.util.concurrent.atomic.AtomicBoolean();
    var replay =
        replay(
            ignored -> {
              if (reject.get()) throw new IllegalStateException("synthetic storage error");
            },
            new AtomicLong());
    var broker = broker();
    replay.initialize(broker);
    replay.step(broker);
    assertTrue(replay.available());
    reject.set(true);
    when(broker.poll(any(Duration.class)))
        .thenReturn(new ConsumerRecords<>(Map.of(P0, List.of(record(0, 1, CONFIRMED))), Map.of()));
    assertThrows(IllegalStateException.class, () -> replay.step(broker));
    assertFalse(replay.available());
    replay.initialize(broker);
    when(broker.poll(any(Duration.class))).thenReturn(ConsumerRecords.empty());
    replay.step(broker);
    assertTrue(replay.available());
    when(broker.endOffsets(anyCollection(), any(Duration.class))).thenThrow(new TimeoutException());
    assertThrows(TimeoutException.class, () -> replay.step(broker));
    assertFalse(replay.available());
  }

  @Test
  void missingPartitionChangedTopologyOrTruncatedEndDoesNotBecomeReady() {
    var replay = replay(ignored -> {}, new AtomicLong());
    var broker = broker();
    when(broker.endOffsets(anyCollection(), any(Duration.class)))
        .thenReturn(Map.of(P0, 2L, P1, 0L));
    assertThrows(IllegalStateException.class, () -> replay.initialize(broker));
    assertFalse(replay.available());
    when(broker.endOffsets(anyCollection(), any(Duration.class)))
        .thenReturn(Map.of(P0, 2L, P1, 0L, P2, 3L));
    replay.initialize(broker);
    replay.step(broker);
    assertTrue(replay.available());
    when(broker.endOffsets(anyCollection(), any(Duration.class)))
        .thenReturn(Map.of(P0, 1L, P1, 0L, P2, 3L));
    assertThrows(IllegalStateException.class, () -> replay.step(broker));
    assertFalse(replay.available());
    when(broker.partitionsFor(eq(TOPIC), any(Duration.class)))
        .thenReturn(List.of(partition(0), partition(1), partition(2), partition(3)));
    assertThrows(IllegalStateException.class, () -> replay.initialize(broker));
    assertFalse(replay.available());
  }

  @Test
  void aWorkerStalledAcrossTheCompactionWindowCannotResumeFromItsOldPosition() {
    var nanos = new AtomicLong();
    var replay = replay(ignored -> {}, nanos);
    var broker = broker();
    replay.initialize(broker);
    replay.step(broker);
    assertTrue(replay.available());
    nanos.addAndGet(Duration.ofHours(23).toNanos());
    assertFalse(replay.available());
    assertThrows(IllegalStateException.class, () -> replay.step(broker));
    assertFalse(replay.available());
  }

  @Test
  void aLogStartThatMovedPastTheAttestedReplayIntervalIsRejected() {
    var replay = replay(ignored -> {}, new AtomicLong());
    var broker = broker();
    when(broker.beginningOffsets(anyCollection(), any(Duration.class)))
        .thenReturn(Map.of(P0, 2L, P1, 0L, P2, 2L));
    assertThrows(IllegalStateException.class, () -> replay.initialize(broker));
    assertFalse(replay.available());
  }

  private static ReviewEvidenceReplay replay(
      java.util.function.Consumer<BookingEligibilityEvidence> store, AtomicLong nanos) {
    var receipt =
        ReviewEvidenceReplayReceipt.parse(NOW.toString(), "0:1,1:0,2:2", "0:1,1:0,2:2", CLOCK);
    return new ReviewEvidenceReplay(receipt, store, CLOCK, nanos::get);
  }

  @SuppressWarnings("unchecked")
  private static Consumer<String, byte[]> broker() {
    var broker = (Consumer<String, byte[]>) mock(Consumer.class);
    when(broker.partitionsFor(eq(TOPIC), any(Duration.class)))
        .thenReturn(List.of(partition(0), partition(1), partition(2)));
    when(broker.beginningOffsets(anyCollection(), any(Duration.class)))
        .thenReturn(Map.of(P0, 1L, P1, 0L, P2, 2L));
    when(broker.endOffsets(anyCollection(), any(Duration.class)))
        .thenReturn(Map.of(P0, 2L, P1, 0L, P2, 3L));
    when(broker.position(eq(P0), any(Duration.class))).thenReturn(2L);
    when(broker.position(eq(P2), any(Duration.class))).thenReturn(3L);
    when(broker.poll(any(Duration.class))).thenReturn(ConsumerRecords.empty());
    return broker;
  }

  private static PartitionInfo partition(int id) {
    return new PartitionInfo(TOPIC, id, Node.noNode(), new Node[0], new Node[0]);
  }
}
