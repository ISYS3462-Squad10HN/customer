package io.roomscanner.customer.discovery.fixtures;

import java.time.Instant;
import java.util.List;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerRecord;

/** A stand-in that also keeps bookings, which it learns again from the topics after a restart. */
interface FixtureBookingPartner extends FixtureResponder {
  List<String> replyTopics();

  /** Learns from a request that CP no longer waits for. */
  void remember(ConsumerRecord<String, byte[]> request);

  /** The decisions CP has not been told about since this object was created. */
  List<ProducerRecord<String, byte[]>> due(Instant now);
}
