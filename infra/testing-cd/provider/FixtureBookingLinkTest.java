package io.roomscanner.customer.discovery.fixtures;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.MockConsumer;
import org.apache.kafka.clients.producer.MockProducer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.clients.producer.RecordMetadata;
import org.apache.kafka.common.PartitionInfo;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.header.internals.RecordHeaders;
import org.apache.kafka.common.record.TimestampType;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** The link relearns bookings from the topics, then answers only new requests. */
class FixtureBookingLinkTest {
  private static final TopicPartition STATUS =
      new TopicPartition("rs.cp.pp.booking-status.request", 0);
  private final MockProducer<String, byte[]> producer =
      new MockProducer<>(true, null, new StringSerializer(), new ByteArraySerializer()) {
        @Override
        public synchronized Future<RecordMetadata> send(ProducerRecord<String, byte[]> message) {
          var failure = beforeSend.apply(message);
          if (failure != null) return CompletableFuture.failedFuture(failure);
          var sent = super.send(message);
          if (!FixtureQuoteCutover.KEY.equals(message.key())) return sent;
          if (publishMarkers) {
            var tp = new TopicPartition(FixtureBookings.CLOSURES, 0);
            var reader =
                consumers.stream()
                    .filter(c -> !c.closed() && c.assignment().contains(tp))
                    .findFirst()
                    .orElseThrow();
            reader.addRecord(
                new ConsumerRecord<>(
                    tp.topic(),
                    0,
                    Math.max(1000L, reader.position(tp)),
                    message.key(),
                    message.value()));
          }
          return markerFuture.apply(sent);
        }
      };
  private Function<ProducerRecord<String, byte[]>, Exception> beforeSend = message -> null;
  private Function<Future<RecordMetadata>, Future<RecordMetadata>> markerFuture =
      Function.identity();
  private boolean publishMarkers = true;
  private Clock clock = Clock.systemUTC();
  private final List<MockConsumer<String, byte[]>> consumers = new ArrayList<>();
  private FixtureBookingLink link;

  @AfterEach
  void stop() {
    if (link != null) link.stop();
  }

  private static MockConsumer<String, byte[]> consumer(long oldMessages) {
    var consumer = new MockConsumer<String, byte[]>("earliest");
    var begin = new HashMap<TopicPartition, Long>();
    var end = new HashMap<TopicPartition, Long>();
    var topics = new ArrayList<>(FixtureBookings.REQUEST_TOPICS);
    topics.add(FixtureBookings.CLOSURES);
    for (var topic : topics) {
      consumer.updatePartitions(topic, List.of(new PartitionInfo(topic, 0, null, null, null)));
      begin.put(new TopicPartition(topic, 0), 0L);
      end.put(new TopicPartition(topic, 0), 0L);
    }
    end.put(STATUS, oldMessages);
    consumer.updateBeginningOffsets(begin);
    consumer.updateEndOffsets(end);
    return consumer;
  }

  private static ConsumerRecord<String, byte[]> statusRequest(long offset, String order) {
    var headers = new RecordHeaders();
    headers.add("correlationId", UUID.randomUUID().toString().getBytes(UTF_8));
    headers.add("replyTo", "rs.pp.cp.booking-status.reply".getBytes(UTF_8));
    var body = "{\"originSquadId\":\"SQUAD-10\",\"orderId\":\"%s\"}".formatted(order);
    return new ConsumerRecord<>(
        STATUS.topic(),
        0,
        offset,
        System.currentTimeMillis(),
        TimestampType.CREATE_TIME,
        0,
        0,
        order,
        body.getBytes(UTF_8),
        headers,
        Optional.empty());
  }

  private void start() {
    var next = consumers.iterator();
    var currencyEpoch = new FixtureQuoteCutover.Session();
    link =
        new FixtureBookingLink(
            () -> new FixtureBookings(currencyEpoch, true),
            next::next,
            producer,
            clock,
            Duration.ofMillis(10));
    link.start();
  }

  private static void await(BooleanSupplier condition) throws InterruptedException {
    long end = System.nanoTime() + Duration.ofSeconds(10).toNanos();
    while (!condition.getAsBoolean()) {
      if (System.nanoTime() > end) throw new AssertionError("Timed out");
      Thread.sleep(10);
    }
  }

  private List<ProducerRecord<String, byte[]>> replies() {
    return producer.history().stream()
        .filter(message -> !FixtureQuoteCutover.KEY.equals(message.key()))
        .toList();
  }

  @Test
  void anAmbiguousMarkerWaitsForTheSameFutureAndItsDurableRecord() throws Exception {
    var customer = new FixtureBookingScenario();
    var seoul = FixtureBookingScenario.room("KR-SEL", "Haneul Suites");
    var pendingQuote = customer.request("booking-quote", "{" + customer.stay(seoul) + "}");
    var reader = consumer(0);
    consumers.add(reader);
    var localTimeout = new CompletableFuture<Boolean>();
    var realAck = new CompletableFuture<Future<RecordMetadata>>();
    var delayed =
        new CompletableFuture<RecordMetadata>() {
          @Override
          public RecordMetadata get(long timeout, TimeUnit unit)
              throws InterruptedException,
                  java.util.concurrent.ExecutionException,
                  TimeoutException {
            if (localTimeout.complete(true)) throw new TimeoutException("only the wait expired");
            return super.get(timeout, unit);
          }
        };
    publishMarkers = false;
    markerFuture =
        sent -> {
          realAck.complete(sent);
          return delayed;
        };
    start();
    localTimeout.get(5, TimeUnit.SECONDS);
    reader.addRecord(pendingQuote);
    var ack = realAck.get().get(5, TimeUnit.SECONDS);
    delayed.complete(ack);
    // The quote has been consumed after the snapshot, but no reply until broker read-back.
    var quotes = new TopicPartition(pendingQuote.topic(), 0);
    await(() -> reader.position(quotes) > pendingQuote.offset());
    assertThat(replies()).isEmpty();
    var marker = producer.history().getFirst();
    reader.addRecord(
        new ConsumerRecord<>(
            marker.topic(), ack.partition(), ack.offset(), marker.key(), marker.value()));
    await(() -> !replies().isEmpty());
    assertThat(
            producer.history().stream()
                .filter(m -> FixtureQuoteCutover.KEY.equals(m.key()))
                .count())
        .isEqualTo(1);
    var quoted = FixtureBookingScenario.json(replies().getFirst());
    assertThat(quoted.path("currency").asString()).isEqualTo("USD");
    assertThat(quoted.path("amountMinor").asLong()).isEqualTo(seoul.price() * 100L * 2);
  }

  private List<String> answered() {
    return replies().stream().map(ProducerRecord::key).toList();
  }

  @Test
  void oldRequestsAreOnlyRememberedAndNewOnesAnswered() throws Exception {
    var consumer = consumer(1);
    consumer.schedulePollTask(() -> consumer.addRecord(statusRequest(0, "old")));
    consumers.add(consumer);
    start();
    await(() -> consumer.assignment().contains(STATUS) && consumer.position(STATUS) == 1);
    consumer.addRecord(statusRequest(1, "new"));
    await(() -> !answered().isEmpty());
    assertThat(answered()).containsExactly("new");
    assertThat(link.isRunning()).isTrue();
  }

  @Test
  void aPollCrossingTheRestartBoundaryAnswersOnlyTheNewCorrelation() throws Exception {
    var consumer = consumer(1);
    var live = statusRequest(1, "new");
    consumer.schedulePollTask(
        () -> {
          consumer.addRecord(statusRequest(0, "old"));
          consumer.addRecord(live);
        });
    consumers.add(consumer);
    start();
    await(() -> !answered().isEmpty());
    assertThat(answered()).containsExactly("new");
    assertThat(replies().getFirst().headers().lastHeader("correlationId").value())
        .isEqualTo(live.headers().lastHeader("correlationId").value());
  }

  @Test
  void liveStatusWaitsForHistoryFromAnotherPartitionBeforeDueOutcomes() throws Exception {
    var customer = new FixtureBookingScenario();
    customer.book(FixtureBookingScenario.BAY);
    var consumer = consumer(0);
    var live = statusRequest(0, customer.order);
    consumer.schedulePollTask(() -> consumer.addRecord(live));
    deliver(consumer, customer.history);
    consumers.add(consumer);
    clock = new ManualClock(FixtureBookingScenario.START.plusSeconds(60));
    start();
    await(() -> !decisions().isEmpty());
    var replies = replies();
    assertThat(replies).hasSize(2);
    assertThat(replies.getFirst().headers().lastHeader("correlationId").value())
        .isEqualTo(live.headers().lastHeader("correlationId").value());
    assertThat(FixtureBookingScenario.json(replies.getFirst()).path("result").asString())
        .isEqualTo("FOUND");
    assertThat(decisions()).containsExactly("CONFIRMED");
  }

  @Test
  void aPersistedCancellationSurvivesReorderedReplayAndAConcurrentStatus() throws Exception {
    var customer = new FixtureBookingScenario();
    var quote =
        customer.ask("booking-quote", "{" + customer.stay(FixtureBookingScenario.BAY) + "}");
    var payment = FixtureBookingScenario.payment(quote);
    customer.later(Duration.ofSeconds(2));
    var cancel = customer.request("booking-cancel", customer.cancel(null, "cus-1", payment));
    var stored = new ArrayList<ProducerRecord<String, byte[]>>();
    var reply = customer.bookings.answer(cancel, stored::add);
    assertThat(stored).hasSize(1);
    var closure = stored.getFirst();
    assertThat(closure.topic()).isEqualTo(FixtureBookings.CLOSURES);
    var record =
        new ConsumerRecord<>(
            closure.topic(),
            0,
            0,
            closure.timestamp(),
            TimestampType.CREATE_TIME,
            0,
            0,
            closure.key(),
            closure.value(),
            new RecordHeaders(),
            Optional.empty());
    customer.now = FixtureBookingScenario.START;
    var create =
        customer.request(
            "booking-create", customer.create(FixtureBookingScenario.BAY, quote, payment));
    var consumer = consumer(0);
    deliver(consumer, List.of(create, record));
    consumer.schedulePollTask(() -> consumer.addRecord(statusRequest(0, closure.key())));
    consumers.add(consumer);
    clock = new ManualClock(FixtureBookingScenario.START.plusSeconds(60));
    start();
    await(() -> !answered().isEmpty());
    var status = FixtureBookingScenario.json(replies().getFirst());
    assertThat(status.path("result").asString()).isEqualTo("TERMINAL_REJECTION");
    assertThat(status.get("paymentDecision"))
        .isEqualTo(FixtureBookingScenario.json(reply).get("paymentDecision"));
    assertThat(decisions()).isEmpty();
  }

  /** A clock that moves only when a test moves it. */
  private static final class ManualClock extends Clock {
    private volatile Instant now;

    private ManualClock(Instant now) {
      this.now = now;
    }

    @Override
    public ZoneId getZone() {
      return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
      return this;
    }

    @Override
    public Instant instant() {
      return now;
    }
  }

  private static void deliver(
      MockConsumer<String, byte[]> consumer, List<ConsumerRecord<String, byte[]>> messages) {
    var ends = new HashMap<TopicPartition, Long>();
    for (var message : messages)
      ends.put(new TopicPartition(message.topic(), 0), message.offset() + 1);
    consumer.updateEndOffsets(ends);
    consumer.schedulePollTask(() -> messages.forEach(consumer::addRecord));
  }

  private List<String> decisions() {
    return producer.history().stream()
        .filter(message -> message.topic().equals("rs.pp.cp.booking-outcome"))
        .map(message -> FixtureBookingScenario.json(message).path("bookingStatus").asString())
        .toList();
  }

  @Test
  void anUndeliveredDecisionIsSentAgainFromTheRememberedRequests() throws Exception {
    var customer = new FixtureBookingScenario();
    customer.book(FixtureBookingScenario.BAY);
    // Both simulated broker connections see the same durable epoch. The failing send below
    // is the booking outcome, not loss of the broker's private compacted history.
    var marker = new FixtureQuoteCutover(List.of(0L), true).marker();
    var history = new ArrayList<>(customer.history);
    history.add(new ConsumerRecord<>(marker.topic(), 0, 0, marker.key(), marker.value()));
    for (int run = 0; run < 2; run++) {
      var consumer = consumer(0);
      deliver(consumer, history);
      consumers.add(consumer);
    }
    clock = new ManualClock(FixtureBookingScenario.START.plusSeconds(20));
    var failures = new AtomicInteger(1);
    beforeSend =
        message ->
            !FixtureQuoteCutover.KEY.equals(message.key()) && failures.getAndDecrement() > 0
                ? new TimeoutException("broker lost")
                : null;
    start();
    await(() -> !decisions().isEmpty());
    assertThat(consumers.getFirst().closed()).isTrue();
    assertThat(decisions()).containsExactly("CONFIRMED");
    assertThat(answered()).as("old requests get no late reply").hasSize(1);
  }

  @Test
  void aSlowSendDoesNotAnnounceADecisionBeforeReadingAnEarlierCancellation() throws Exception {
    var customer = new FixtureBookingScenario();
    var bookingId = customer.book(FixtureBookingScenario.BAY).path("bookingId").asString();
    var consumer = consumer(0);
    deliver(consumer, List.copyOf(customer.history));
    consumers.add(consumer);
    var manual = new ManualClock(FixtureBookingScenario.START.plusSeconds(14));
    clock = manual;
    var slow = new AtomicInteger(1);
    beforeSend =
        message -> {
          if (!FixtureQuoteCutover.KEY.equals(message.key()) && slow.getAndDecrement() > 0) {
            customer.later(Duration.ofMillis(14_500));
            consumer.addRecord(
                customer.request("booking-cancel", customer.cancel(bookingId, "cus-1", null)));
            manual.now = FixtureBookingScenario.START.plusSeconds(18);
          }
          return null;
        };
    start();
    var creates = new TopicPartition("rs.cp.pp.booking-create.request", 0);
    await(() -> consumer.assignment().contains(creates) && consumer.position(creates) > 0);
    consumer.addRecord(statusRequest(0, "another"));
    await(() -> !decisions().isEmpty());
    assertThat(decisions()).containsExactly("CANCELLED_BY_CUSTOMER");
  }

  @Test
  void aLateReplyWaitsWithoutHoldingUpOtherRequests() throws Exception {
    var customer = new FixtureBookingScenario();
    var consumer = consumer(0);
    consumers.add(consumer);
    var manual = new ManualClock(FixtureBookingScenario.START);
    clock = manual;
    start();
    var quotes = new TopicPartition("rs.cp.pp.booking-quote.request", 0);
    await(() -> consumer.assignment().contains(quotes) && consumer.position(quotes) == 0);
    var late = FixtureBookingScenario.room("JP-TYO", "Kiri Guesthouse");
    consumer.addRecord(customer.request("booking-quote", "{" + customer.stay(late) + "}"));
    await(() -> consumer.position(quotes) == 1);
    consumer.addRecord(statusRequest(0, "another"));
    await(() -> answered().contains("another"));
    assertThat(answered()).containsExactly("another");

    manual.now = FixtureBookingScenario.START.plusSeconds(11);
    await(() -> answered().size() == 2);
    assertThat(answered()).containsExactly("another", customer.order);
  }

  @Test
  void failedCurrencyBoundaryAcknowledgementExposesNoLiveReply() throws Exception {
    var first = consumer(0);
    first.schedulePollTask(() -> first.addRecord(statusRequest(0, "during-cutover")));
    var next = consumer(0);
    consumers.add(first);
    consumers.add(next);
    var failures = new AtomicInteger(1);
    beforeSend =
        message ->
            FixtureQuoteCutover.KEY.equals(message.key()) && failures.getAndDecrement() > 0
                ? new TimeoutException("boundary not acknowledged")
                : null;
    start();
    await(() -> first.closed() && !producer.history().isEmpty());
    assertThat(answered()).isEmpty();
    next.addRecord(statusRequest(0, "after-cutover"));
    await(() -> !answered().isEmpty());
    assertThat(answered()).containsExactly("after-cutover");
  }

  @Test
  void aMissingTopicOrBrokerFailureIsRetriedFromTheStart() throws Exception {
    // Commerce may create its request topics after this stand-in starts.
    consumers.add(new MockConsumer<>("earliest"));
    var broken = consumer(0);
    broken.setPollException(new org.apache.kafka.common.KafkaException("broker lost"));
    consumers.add(broken);
    var healthy = consumer(0);
    healthy.schedulePollTask(() -> {});
    healthy.schedulePollTask(() -> healthy.addRecord(statusRequest(0, "after-recovery")));
    consumers.add(healthy);
    start();
    await(() -> answered().contains("after-recovery"));
    assertThat(consumers.getFirst().closed()).isTrue();
    assertThat(broken.closed()).isTrue();
  }

  @Test
  void stoppingClosesTheConnection() throws Exception {
    consumers.add(consumer(0));
    start();
    await(() -> !consumers.getFirst().assignment().isEmpty());
    link.stop();
    assertThat(link.isRunning()).isFalse();
    assertThat(consumers.getFirst().closed()).isTrue();
    assertThat(producer.closed()).isTrue();
  }
}
