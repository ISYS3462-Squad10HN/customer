package io.roomscanner.customer.discovery.adapters.out.kafka;

import static java.nio.charset.StandardCharsets.UTF_8;

import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.function.LongSupplier;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.core.KafkaTemplate;

final class SearchExchange implements ProviderCatalogue.Exchange {
  static final String REQUEST = "rs.cp.pp.room-search.request";
  static final String REPLY = "rs.pp.cp.room-search.reply";
  static final String ROOM_REPLY = "rs.pp.cp.provider-rooms.reply";
  private final ReplyAssignment assignment;

  private record Pending(String topic, String key, CompletableFuture<byte[]> value) {}

  private final KafkaTemplate<String, byte[]> kafka;
  private final ConcurrentMap<String, Pending> pending = new ConcurrentHashMap<>();
  // Reserve one slot per exact worker, even when synchronous catalogue calls saturate.
  private final Semaphore exact = new Semaphore(4);
  private final Semaphore catalogue = new Semaphore(60);
  private final LongSupplier clock;

  SearchExchange(KafkaTemplate<String, byte[]> kafka, ReplyAssignment assignment) {
    this(kafka, assignment, System::nanoTime);
  }

  SearchExchange(
      KafkaTemplate<String, byte[]> kafka, ReplyAssignment assignment, LongSupplier clock) {
    this.clock = clock;
    this.assignment = assignment;
    this.kafka = kafka;
  }

  @Override
  public byte[] request(byte[] body) throws TimeoutException {
    return call(
        exact,
        REQUEST,
        REPLY,
        UUID.randomUUID().toString(),
        null,
        body,
        4,
        clock.getAsLong() + 8_700_000_000L);
  }

  byte[] rooms(byte[] body) throws TimeoutException {
    return exchange("rs.cp.pp.provider-rooms.request", ROOM_REPLY, body);
  }

  byte[] ranked(byte[] body) throws TimeoutException {
    return exchange(REQUEST, REPLY, body);
  }

  private byte[] exchange(String topic, String replyTopic, byte[] body) throws TimeoutException {
    return call(
        catalogue,
        topic,
        replyTopic,
        UUID.randomUUID().toString(),
        null,
        body,
        1,
        clock.getAsLong() + 1_700_000_000L);
  }

  byte[] pms(String topic, String response, String id, String key, byte[] data, long deadline)
      throws TimeoutException {
    return call(catalogue, topic, response, id, key, data, 1, deadline);
  }

  private long remaining(long deadline) throws TimeoutException {
    long left = deadline - clock.getAsLong();
    if (left <= 0) throw new TimeoutException();
    return left;
  }

  private byte[] call(
      Semaphore capacity,
      String topic,
      String replyTopic,
      String id,
      String key,
      byte[] body,
      int attempts,
      long stop)
      throws TimeoutException {
    if (!assignment.ready(replyTopic)) throw new TimeoutException();
    String sent = Instant.now().toString();
    var reply = new CompletableFuture<byte[]>();
    if (!capacity.tryAcquire()) throw new TimeoutException();
    pending.put(id, new Pending(replyTopic, key, reply));
    try {
      for (int attempt = 0; attempt < attempts; attempt++) {
        if (attempt > 0) {
          int delay = 50 << (attempt - 1);
          long pause =
              TimeUnit.MILLISECONDS.toNanos(delay + ThreadLocalRandom.current().nextInt(delay));
          if (pause >= remaining(stop)) throw new TimeoutException();
          TimeUnit.NANOSECONDS.sleep(pause);
          remaining(stop);
          if (reply.isDone()) {
            var value = reply.get();
            remaining(stop);
            return value;
          }
        }
        if (!assignment.ready(replyTopic)) throw new TimeoutException();
        var request = new ProducerRecord<>(topic, key == null ? id : key, body);
        if (key == null)
          request
              .headers()
              .add("correlationId", id.getBytes(UTF_8))
              .add("idempotencyKey", id.getBytes(UTF_8))
              .add("replyTo", replyTopic.getBytes(UTF_8))
              .add("sentAt", sent.getBytes(UTF_8));
        long now = clock.getAsLong();
        long deadline = now + Math.min(stop - now, 2_000_000_000L);
        remaining(deadline);
        try {
          var ack = kafka.send(request);
          ack.get(remaining(deadline), TimeUnit.NANOSECONDS);
          var value = reply.get(remaining(deadline), TimeUnit.NANOSECONDS);
          remaining(deadline);
          return value;
        } catch (ExecutionException
            | TimeoutException
            | org.apache.kafka.common.KafkaException
            | org.springframework.kafka.KafkaException failure) {
          if (attempt == attempts - 1) throw new TimeoutException();
          remaining(stop);
        }
      }
      throw new TimeoutException();
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      throw new TimeoutException();
    } catch (ExecutionException failure) {
      throw new TimeoutException();
    } finally {
      pending.remove(id);
      capacity.release();
    }
  }

  // Each active instance needs a distinct group so it sees its own correlated replies.
  @KafkaListener(
      topics = "#{@discoveryReplyTopics}",
      concurrency = "1",
      groupId = "${discovery.catalogue.reply-group}",
      containerFactory = "searchReplies")
  public void receive(ConsumerRecord<String, byte[]> record) {
    if (record.value() == null || record.value().length > 262144) return;
    if (record.topic().startsWith("pms.search.")) {
      try {
        var node = ProviderCatalogue.JSON.readTree(record.value());
        if (node != null) complete(record, node.path("correlationId").asString(""));
      } catch (tools.jackson.core.JacksonException ignored) {
        // An unreadable envelope cannot be correlated.
      }
      return;
    }
    var headers = record.headers().headers("correlationId").iterator();
    if (!headers.hasNext()) return;
    var id = headers.next().value();
    if (id == null || id.length != 36 || headers.hasNext()) return;
    complete(record, new String(id, UTF_8));
  }

  private void complete(ConsumerRecord<String, byte[]> record, String id) {
    var reply = pending.get(id);
    if (reply != null
        && reply.topic().equals(record.topic())
        && (reply.key() == null || reply.key().equals(record.key())))
      reply.value().complete(record.value());
  }
}
