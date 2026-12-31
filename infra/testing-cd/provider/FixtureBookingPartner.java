package io.roomscanner.customer.discovery.fixtures;

import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.TopicPartition;

/** A stand-in that also keeps bookings, which it learns again from the topics after a restart. */
interface FixtureBookingPartner extends FixtureResponder {
  List<String> replyTopics();

  default void checkRecoveryRecord(ConsumerRecord<String, byte[]> record) {}

  /** Install any private replay metadata before serving messages from this broker snapshot. */
  default void restore(
      List<ConsumerRecord<String, byte[]>> history,
      Map<TopicPartition, Long> ends,
      Consumer<ProducerRecord<String, byte[]>> persist) {
    restore(history);
  }

  /** Learns from requests that CP no longer waits for, oldest first. */
  default void restore(List<ConsumerRecord<String, byte[]>> history) {
    history.stream()
        .sorted(Comparator.comparingLong(ConsumerRecord::timestamp))
        .forEach(this::answer);
  }

  /** Also saves what must outlive the request topics. By default nothing must. */
  default ProducerRecord<String, byte[]> answer(
      ConsumerRecord<String, byte[]> request, Consumer<ProducerRecord<String, byte[]>> persist) {
    return answer(request);
  }

  /** The decisions CP has not been told about since this object was created. */
  List<ProducerRecord<String, byte[]>> due(Instant now);
}
