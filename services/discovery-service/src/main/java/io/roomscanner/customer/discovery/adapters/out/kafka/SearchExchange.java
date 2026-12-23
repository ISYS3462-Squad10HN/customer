package io.roomscanner.customer.discovery.adapters.out.kafka;

import static java.nio.charset.StandardCharsets.UTF_8;

import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.*;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.core.KafkaTemplate;

final class SearchExchange implements ProviderCatalogue.Exchange {
  static final String REQUEST = "rs.cp.pp.room-search.request";
  static final String REPLY = "rs.pp.cp.room-search.reply";
  private final KafkaTemplate<String, byte[]> kafka;
  private final ConcurrentMap<String, CompletableFuture<byte[]>> pending =
      new ConcurrentHashMap<>();
  private final Semaphore capacity = new Semaphore(64);

  SearchExchange(KafkaTemplate<String, byte[]> kafka) {
    this.kafka = kafka;
  }

  @Override
  public byte[] request(byte[] body) throws TimeoutException {
    String id = UUID.randomUUID().toString();
    String sent = Instant.now().toString();
    var reply = new CompletableFuture<byte[]>();
    if (!capacity.tryAcquire()) throw new TimeoutException();
    pending.put(id, reply);
    try {
      for (int attempt = 0; attempt < 4; attempt++) {
        if (attempt > 0) {
          int delay = 50 << (attempt - 1);
          Thread.sleep(delay + ThreadLocalRandom.current().nextInt(delay));
          if (reply.isDone()) return reply.get();
        }
        var request = new ProducerRecord<>(REQUEST, id, body);
        request
            .headers()
            .add("correlationId", id.getBytes(UTF_8))
            .add("idempotencyKey", id.getBytes(UTF_8))
            .add("replyTo", REPLY.getBytes(UTF_8))
            .add("sentAt", sent.getBytes(UTF_8));
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
        try {
          kafka.send(request).get(deadline - System.nanoTime(), TimeUnit.NANOSECONDS);
          return reply.get(deadline - System.nanoTime(), TimeUnit.NANOSECONDS);
        } catch (ExecutionException
            | TimeoutException
            | org.apache.kafka.common.KafkaException
            | org.springframework.kafka.KafkaException failure) {
          if (attempt == 3) throw new TimeoutException();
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
      topics = REPLY,
      groupId = "${discovery.catalogue.reply-group}",
      containerFactory = "searchReplies")
  public void receive(ConsumerRecord<String, byte[]> record) {
    var headers = record.headers().headers("correlationId").iterator();
    if (!headers.hasNext()) return;
    var id = headers.next().value();
    if (id == null || id.length != 36 || headers.hasNext()) return;
    var reply = pending.get(new String(id, UTF_8));
    if (reply != null) reply.complete(record.value());
  }
}
