package io.roomscanner.customer.discovery.adapters.out.kafka;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.junit.jupiter.api.Test;
import org.springframework.kafka.core.KafkaTemplate;

class SearchExchangeTest {
  @Test
  @SuppressWarnings("unchecked")
  void retriesSameRequestAndIgnoresUnrelatedDuplicateAndLateReplies() throws Exception {
    KafkaTemplate<String, byte[]> kafka = mock(KafkaTemplate.class);
    var exchange = new SearchExchange(kafka);
    var attempts = new AtomicInteger();
    var key = new AtomicReference<String>();
    when(kafka.send(any(ProducerRecord.class)))
        .thenAnswer(
            call -> {
              ProducerRecord<String, byte[]> message = call.getArgument(0);
              assertThat(message.topic()).isEqualTo(SearchExchange.REQUEST);
              String id = new String(message.headers().lastHeader("correlationId").value(), UTF_8);
              assertThat(UUID.fromString(id).toString()).isEqualTo(id);
              assertThat(new String(message.headers().lastHeader("idempotencyKey").value(), UTF_8))
                  .isEqualTo(id);
              assertThat(new String(message.headers().lastHeader("replyTo").value(), UTF_8))
                  .isEqualTo(SearchExchange.REPLY);
              if (attempts.incrementAndGet() == 1) {
                key.set(id);
                return CompletableFuture.failedFuture(new IllegalStateException());
              }
              assertThat(id).isEqualTo(key.get());
              exchange.receive(reply(UUID.randomUUID().toString(), "other"));
              var duplicate = reply(id, "duplicate");
              duplicate.headers().add("correlationId", id.getBytes(UTF_8));
              exchange.receive(duplicate);
              exchange.receive(reply(id, "expected"));
              exchange.receive(reply(id, "late"));
              return CompletableFuture.completedFuture(null);
            });
    assertThat(exchange.request(new byte[0])).isEqualTo("expected".getBytes(UTF_8));
    assertThat(attempts.get()).isEqualTo(2);
  }

  private static ConsumerRecord<String, byte[]> reply(String id, String text) {
    var record =
        new ConsumerRecord<String, byte[]>(SearchExchange.REPLY, 0, 0, null, text.getBytes(UTF_8));
    record.headers().add("correlationId", id.getBytes(UTF_8));
    return record;
  }
}
