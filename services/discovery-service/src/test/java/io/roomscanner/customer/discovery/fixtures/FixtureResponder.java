package io.roomscanner.customer.discovery.fixtures;

import java.time.Duration;
import java.util.List;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerRecord;

/** A partner stand-in that answers Kafka requests. */
interface FixtureResponder {
  String[] requestTopics();

  /** Returns null when the partner must stay silent. */
  ProducerRecord<String, byte[]> answer(ConsumerRecord<String, byte[]> request);

  /** When to send each copy of the reply, counted from the request. */
  List<Duration> sendAfter(ConsumerRecord<String, byte[]> request);
}
