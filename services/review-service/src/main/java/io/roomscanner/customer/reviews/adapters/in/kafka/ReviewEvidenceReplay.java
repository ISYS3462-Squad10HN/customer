package io.roomscanner.customer.reviews.adapters.in.kafka;

import static io.roomscanner.customer.reviews.adapters.in.kafka.ReviewEvidenceReplayReceipt.PARTITIONS;

import io.roomscanner.customer.reviews.application.port.ReviewEligibilityAvailability;
import io.roomscanner.customer.reviews.domain.BookingEligibilityEvidence;
import java.time.Clock;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.function.LongSupplier;
import java.util.stream.Collectors;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.common.TopicPartition;

/** One worker reads every partition, from the beginning, without trusting group offsets. */
final class ReviewEvidenceReplay implements ReviewEligibilityAvailability {
  private static final Duration BROKER_TIMEOUT = Duration.ofSeconds(3);
  private static final Duration POLL_TIMEOUT = Duration.ofMillis(500);
  private static final long READINESS_LEASE = Duration.ofSeconds(5).toNanos();
  private static final long MAX_RECOVERY_GAP = Duration.ofHours(23).toNanos();
  private final ReviewEvidenceReplayReceipt receipt;
  private final java.util.function.Consumer<BookingEligibilityEvidence> store;
  private final Clock clock;
  private final LongSupplier nanoTime;
  private Map<TopicPartition, Long> previousEnd = Map.of();
  private boolean caughtUp;
  private long replayStarted;
  private long replayWindow;
  private volatile boolean ready;
  private volatile long checkedAt;

  ReviewEvidenceReplay(
      ReviewEvidenceReplayReceipt receipt,
      java.util.function.Consumer<BookingEligibilityEvidence> store,
      Clock clock,
      LongSupplier nanoTime) {
    this.receipt = receipt;
    this.store = store;
    this.clock = clock;
    this.nanoTime = nanoTime;
  }

  void initialize(Consumer<String, byte[]> consumer) {
    unavailable();
    caughtUp = false;
    previousEnd = receipt.endOffsets();
    replayStarted = nanoTime.getAsLong();
    replayWindow = Duration.between(clock.instant(), receipt.expiresAt()).toNanos();
    requireWithinWindow();
    requirePartitions(consumer);
    consumer.assign(PARTITIONS);
    var beginning = offsets(consumer.beginningOffsets(PARTITIONS, BROKER_TIMEOUT));
    previousEnd = end(consumer);
    for (TopicPartition partition : PARTITIONS) {
      var start = beginning.get(partition);
      if (start > previousEnd.get(partition) || start > receipt.startOffsets().get(partition)) {
        throw incomplete();
      }
      consumer.seek(partition, start);
    }
  }

  void step(Consumer<String, byte[]> consumer) {
    try {
      requireWithinWindow();
      requirePartitions(consumer);
      var records = consumer.poll(POLL_TIMEOUT);
      if (!records.isEmpty()) unavailable();
      for (var record : records) {
        if (!PARTITIONS.contains(new TopicPartition(record.topic(), record.partition()))) {
          throw incomplete();
        }
        // The store returns only after its transaction, including any conflict, commits.
        store.accept(ReviewEvidenceRecord.parse(record));
      }
      var end = end(consumer);
      boolean allCaughtUp = true;
      for (TopicPartition partition : PARTITIONS) {
        // Gaps from compaction/control records do not need fake database writes. A position is
        // safe to compare only after every record returned by this poll has reached the store.
        long next = consumer.position(partition, BROKER_TIMEOUT);
        if (next > end.get(partition)) throw incomplete();
        allCaughtUp &= next == end.get(partition);
      }
      requireWithinWindow();
      previousEnd = end;
      if (allCaughtUp) {
        caughtUp = true;
        checkedAt = nanoTime.getAsLong();
        ready = true;
      } else {
        unavailable();
      }
    } catch (RuntimeException failure) {
      unavailable();
      throw failure;
    }
  }

  private void requireWithinWindow() {
    if (!caughtUp) {
      long elapsed = nanoTime.getAsLong() - replayStarted;
      if (elapsed < 0
          || elapsed >= replayWindow
          || !clock.instant().isBefore(receipt.expiresAt())) {
        throw incomplete();
      }
      return;
    }
    long sinceCatchUp = nanoTime.getAsLong() - checkedAt;
    if (sinceCatchUp < 0 || sinceCatchUp >= MAX_RECOVERY_GAP) throw incomplete();
  }

  private static void requirePartitions(Consumer<String, byte[]> consumer) {
    var metadata = consumer.partitionsFor(ReviewEvidenceRecord.TOPIC, BROKER_TIMEOUT);
    Set<TopicPartition> actual =
        metadata.stream()
            .map(info -> new TopicPartition(info.topic(), info.partition()))
            .collect(Collectors.toUnmodifiableSet());
    if (metadata.size() != PARTITIONS.size() || !actual.equals(PARTITIONS)) throw incomplete();
  }

  private Map<TopicPartition, Long> end(Consumer<String, byte[]> consumer) {
    var end = offsets(consumer.endOffsets(PARTITIONS, BROKER_TIMEOUT));
    for (TopicPartition partition : PARTITIONS) {
      if (end.get(partition) < previousEnd.get(partition)) throw incomplete();
    }
    return end;
  }

  private static Map<TopicPartition, Long> offsets(Map<TopicPartition, Long> supplied) {
    if (!supplied.keySet().equals(PARTITIONS)) throw incomplete();
    var result = new HashMap<TopicPartition, Long>();
    for (TopicPartition partition : PARTITIONS) {
      Long offset = supplied.get(partition);
      if (offset == null || offset < 0) throw incomplete();
      result.put(partition, offset);
    }
    return result;
  }

  void unavailable() {
    ready = false;
  }

  @Override
  public boolean available() {
    if (!ready) return false;
    long elapsed = nanoTime.getAsLong() - checkedAt;
    return elapsed >= 0 && elapsed < READINESS_LEASE;
  }

  private static IllegalStateException incomplete() {
    return new IllegalStateException("Review evidence replay is unavailable");
  }
}
