package io.roomscanner.customer.reviews.adapters.in.kafka;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import org.apache.kafka.common.TopicPartition;

/** Owner-recorded barrier from the authoritative resend run, not a producer-issued receipt. */
record ReviewEvidenceReplayReceipt(
    Instant expiresAt,
    Map<TopicPartition, Long> startOffsets,
    Map<TopicPartition, Long> endOffsets) {
  static final Set<TopicPartition> PARTITIONS =
      Set.of(
          new TopicPartition(ReviewEvidenceRecord.TOPIC, 0),
          new TopicPartition(ReviewEvidenceRecord.TOPIC, 1),
          new TopicPartition(ReviewEvidenceRecord.TOPIC, 2));
  // Leave margin inside the broker's 24-hour minimum compaction lag.
  private static final Duration WINDOW = Duration.ofHours(23);

  ReviewEvidenceReplayReceipt {
    startOffsets = Map.copyOf(startOffsets);
    endOffsets = Map.copyOf(endOffsets);
    if (!startOffsets.keySet().equals(PARTITIONS) || !endOffsets.keySet().equals(PARTITIONS)) {
      throw new IllegalArgumentException("Review evidence requires every partition offset");
    }
    for (var partition : PARTITIONS) {
      if (startOffsets.get(partition) < 0
          || endOffsets.get(partition) < startOffsets.get(partition)) {
        throw new IllegalArgumentException("Review evidence offsets are inconsistent");
      }
    }
  }

  static ReviewEvidenceReplayReceipt parse(
      String startedAt, String startOffsets, String endOffsets, Clock clock) {
    try {
      Instant start = Instant.parse(startedAt);
      Instant now = clock.instant();
      if (start.isAfter(now) || !now.isBefore(start.plus(WINDOW))) {
        throw new IllegalArgumentException();
      }
      return new ReviewEvidenceReplayReceipt(
          start.plus(WINDOW), offsets(startOffsets), offsets(endOffsets));
    } catch (RuntimeException invalid) {
      throw new IllegalArgumentException(
          "Recent Commerce resend and complete offsets are required");
    }
  }

  private static Map<TopicPartition, Long> offsets(String offsets) {
    var positions = new HashMap<TopicPartition, Long>();
    for (String pair : offsets.split(",", -1)) {
      String[] parts = pair.split(":", -1);
      if (parts.length != 2 || !parts[0].matches("[0-2]") || !parts[1].matches("[0-9]+")) {
        throw new IllegalArgumentException();
      }
      var partition = new TopicPartition(ReviewEvidenceRecord.TOPIC, Integer.parseInt(parts[0]));
      if (positions.putIfAbsent(partition, Long.parseLong(parts[1])) != null) {
        throw new IllegalArgumentException();
      }
    }
    return positions;
  }
}
