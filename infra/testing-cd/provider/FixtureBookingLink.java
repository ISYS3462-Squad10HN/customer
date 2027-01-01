package io.roomscanner.customer.discovery.fixtures;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.Producer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.clients.producer.RecordMetadata;
import org.apache.kafka.common.TopicPartition;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;

/**
 * Connects a {@link FixtureBookingPartner} to Kafka on one thread.
 *
 * <p>A deployment restarts this stand-in, so it first reads every request the topics still hold.
 * Only then does it answer. It uses no consumer group, because it always starts from the beginning.
 */
final class FixtureBookingLink implements SmartLifecycle {
  private static final Logger LOG = LoggerFactory.getLogger(FixtureBookingLink.class);
  private static final Duration POLL = Duration.ofMillis(200);
  private static final Duration LOOKUP_LIMIT = Duration.ofSeconds(10);
  private static final long SEND_LIMIT_SECONDS = 10;

  private record LateReply(Instant at, ProducerRecord<String, byte[]> message) {}

  private final Supplier<FixtureBookingPartner> partners;
  private final Supplier<Consumer<String, byte[]>> consumers;
  private final Producer<String, byte[]> producer;
  private final Clock clock;
  private final Duration retryDelay;
  private volatile Thread worker;

  FixtureBookingLink(
      Supplier<FixtureBookingPartner> partners,
      Supplier<Consumer<String, byte[]>> consumers,
      Producer<String, byte[]> producer,
      Clock clock,
      Duration retryDelay) {
    this.partners = partners;
    this.consumers = consumers;
    this.producer = producer;
    this.clock = clock;
    this.retryDelay = retryDelay;
  }

  @Override
  public void start() {
    worker = Thread.ofPlatform().name("fixture-bookings").start(this::run);
  }

  @Override
  public boolean isRunning() {
    return worker != null && worker.isAlive();
  }

  @Override
  public void stop() {
    if (worker == null) return;
    worker.interrupt();
    try {
      worker.join(TimeUnit.SECONDS.toMillis(SEND_LIMIT_SECONDS));
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
    }
    producer.close(Duration.ofSeconds(1));
  }

  private void run() {
    while (!Thread.currentThread().isInterrupted()) {
      try (var consumer = consumers.get()) {
        serve(consumer);
      } catch (RuntimeException failure) {
        if (Thread.currentThread().isInterrupted()) return;
        // Starting again from the topics also repeats any outcome that was not delivered.
        LOG.warn("The booking stand-in lost Kafka and starts again: {}", failure.toString());
        pause();
      }
    }
  }

  private void serve(Consumer<String, byte[]> consumer) {
    var bookings = partners.get();
    var partitions = Stream.of(bookings.requestTopics()).flatMap(t -> partitions(consumer, t));
    consumer.assign(partitions.toList());
    consumer.seekToBeginning(consumer.assignment());
    var ends = consumer.endOffsets(consumer.assignment(), LOOKUP_LIMIT);
    var live = new ArrayList<ConsumerRecord<String, byte[]>>();
    var history = new ArrayList<ConsumerRecord<String, byte[]>>();
    while (ends.entrySet().stream()
        .anyMatch(end -> consumer.position(end.getKey()) < end.getValue())) {
      for (var record : consumer.poll(POLL)) {
        var partition = new TopicPartition(record.topic(), record.partition());
        if (record.offset() < ends.get(partition)) history.add(record);
        else live.add(record);
      }
      if (Thread.currentThread().isInterrupted()) return;
    }
    // A previous attempt's marker may already have crossed the initial end-offset snapshot.
    live.stream().filter(FixtureQuoteCutover::isMarker).forEach(history::add);
    var markerAck = new AtomicReference<RecordMetadata>();
    bookings.restore(
        history,
        ends,
        record -> {
          var metadata = send(record);
          if (isCurrencyMarker(record)) markerAck.set(metadata);
        });
    history.clear();
    if (markerAck.get() != null) readBackCurrencyMarker(consumer, bookings, live, markerAck.get());
    bookings.replyTopics().forEach(producer::partitionsFor);
    var lateReplies = new ArrayList<LateReply>();
    answer(bookings, live.stream(), lateReplies);
    live.clear();
    LOG.info("The booking stand-in is ready to answer on {}", bookings.replyTopics());
    while (!Thread.currentThread().isInterrupted()) {
      // Taken before reading, so a slow send cannot announce a decision ahead of a cancellation.
      var readUpTo = clock.instant();
      answer(bookings, StreamSupport.stream(consumer.poll(POLL).spliterator(), false), lateReplies);
      var ready = lateReplies.stream().filter(late -> !late.at().isAfter(clock.instant())).toList();
      ready.forEach(late -> send(late.message()));
      lateReplies.removeAll(ready);
      bookings.due(readUpTo).forEach(this::send);
    }
  }

  /**
   * A successful send alone is not a read of the authoritative recovery history. Buffer live
   * requests.
   */
  private static void readBackCurrencyMarker(
      Consumer<String, byte[]> consumer,
      FixtureBookingPartner bookings,
      List<ConsumerRecord<String, byte[]>> live,
      RecordMetadata ack) {
    if (!ack.hasOffset()) throw new IllegalStateException("Missing currency marker offset");
    long deadline = System.nanoTime() + LOOKUP_LIMIT.toNanos();
    while (System.nanoTime() < deadline && !Thread.currentThread().isInterrupted()) {
      boolean observed = false;
      for (var record : consumer.poll(POLL)) {
        live.add(record);
        bookings.checkRecoveryRecord(record);
        observed |=
            FixtureQuoteCutover.isMarker(record)
                && record.partition() == ack.partition()
                && record.offset() >= ack.offset();
      }
      if (observed) return;
    }
    throw new IllegalStateException("Fixture currency boundary not visible; do not serve bookings");
  }

  private static Stream<TopicPartition> partitions(
      Consumer<String, byte[]> consumer, String topic) {
    var found = consumer.partitionsFor(topic, LOOKUP_LIMIT);
    if (found == null || found.isEmpty())
      throw new IllegalStateException("Topic " + topic + " does not exist yet");
    return found.stream().map(partition -> new TopicPartition(topic, partition.partition()));
  }

  /** One poll can return a cancellation before the create it follows. */
  private void answer(
      FixtureBookingPartner bookings,
      Stream<ConsumerRecord<String, byte[]>> records,
      List<LateReply> lateReplies) {
    var batch = records.toList();
    batch.forEach(bookings::checkRecoveryRecord);
    batch.stream()
        .filter(record -> !record.topic().equals(FixtureBookings.CLOSURES))
        .sorted(Comparator.comparingLong(ConsumerRecord::timestamp))
        .forEach(
            request -> {
              var reply = bookings.answer(request, this::send);
              if (reply == null) return;
              for (var delay : bookings.sendAfter(request)) {
                if (delay.isZero()) send(reply);
                else lateReplies.add(new LateReply(clock.instant().plus(delay), reply));
              }
            });
  }

  private static boolean isCurrencyMarker(ProducerRecord<String, byte[]> message) {
    return FixtureBookings.CLOSURES.equals(message.topic())
        && FixtureQuoteCutover.KEY.equals(message.key());
  }

  private RecordMetadata send(ProducerRecord<String, byte[]> message) {
    try {
      var submitted = producer.send(message);
      while (true) {
        try {
          return submitted.get(SEND_LIMIT_SECONDS, TimeUnit.SECONDS);
        } catch (TimeoutException waiting) {
          // This only timed out waiting locally. The broker may still append this exact send.
          if (!isCurrencyMarker(message)) throw waiting;
        }
      }
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(
          "Interrupted while sending to " + message.topic(), interrupted);
    } catch (ExecutionException | TimeoutException failure) {
      throw new IllegalStateException("Could not send to " + message.topic(), failure);
    }
  }

  private void pause() {
    try {
      Thread.sleep(retryDelay);
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
    }
  }
}
