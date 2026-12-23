package io.roomscanner.customer.discovery.adapters.out.kafka;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeoutException;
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

  @Test
  @SuppressWarnings("unchecked")
  void fourFailedSendsKeepOneIdentityAndLateReplyCannotCompleteTheNextRequest() throws Exception {
    KafkaTemplate<String, byte[]> kafka = mock(KafkaTemplate.class);
    var exchange = new SearchExchange(kafka);
    var attempts = new AtomicInteger();
    var firstId = new AtomicReference<String>();
    var firstSentAt = new AtomicReference<String>();
    when(kafka.send(any(ProducerRecord.class)))
        .thenAnswer(
            call -> {
              ProducerRecord<String, byte[]> record = call.getArgument(0);
              int attempt = attempts.incrementAndGet();
              String id = record.key();
              if (attempt <= 4) {
                String sentAt = new String(record.headers().lastHeader("sentAt").value(), UTF_8);
                if (attempt == 1) {
                  firstId.set(id);
                  firstSentAt.set(sentAt);
                }
                assertThat(id).isEqualTo(firstId.get());
                assertThat(sentAt).isEqualTo(firstSentAt.get());
                assertThat(record.headers().lastHeader("correlationId").value())
                    .isEqualTo(id.getBytes(UTF_8));
                assertThat(record.headers().lastHeader("idempotencyKey").value())
                    .isEqualTo(id.getBytes(UTF_8));
                assertThat(record.value()).isEqualTo("first".getBytes(UTF_8));
                return CompletableFuture.failedFuture(new IllegalStateException());
              }
              assertThat(id).isNotEqualTo(firstId.get());
              exchange.receive(reply(firstId.get(), "expired"));
              exchange.receive(reply(id, "current"));
              return CompletableFuture.completedFuture(null);
            });
    assertThatThrownBy(() -> exchange.request("first".getBytes(UTF_8)))
        .isInstanceOf(TimeoutException.class);
    assertThat(attempts.get()).isEqualTo(4);
    assertThat(exchange.request("second".getBytes(UTF_8))).isEqualTo("current".getBytes(UTF_8));
    assertThat(attempts.get()).isEqualTo(5);
  }

  @Test
  @SuppressWarnings("unchecked")
  void twoActiveReplicasOnlyCompleteTheirOwnCorrelationWhenBothReceiveEveryReply()
      throws Exception {
    KafkaTemplate<String, byte[]> a = mock(KafkaTemplate.class);
    KafkaTemplate<String, byte[]> b = mock(KafkaTemplate.class);
    var replicaA = new SearchExchange(a);
    var replicaB = new SearchExchange(b);
    var aId = new AtomicReference<String>();
    when(b.send(any(ProducerRecord.class)))
        .thenAnswer(
            call -> {
              ProducerRecord<String, byte[]> record = call.getArgument(0);
              assertThat(record.key()).isNotEqualTo(aId.get());
              for (var replica : new SearchExchange[] {replicaA, replicaB}) {
                replica.receive(reply(record.key(), "B"));
                replica.receive(reply(aId.get(), "A"));
              }
              return CompletableFuture.completedFuture(null);
            });
    when(a.send(any(ProducerRecord.class)))
        .thenAnswer(
            call -> {
              ProducerRecord<String, byte[]> record = call.getArgument(0);
              aId.set(record.key());
              // A's request is pending while B sends; no background scheduling or sleep required.
              assertThat(replicaB.request(new byte[0])).isEqualTo("B".getBytes(UTF_8));
              return CompletableFuture.completedFuture(null);
            });
    assertThat(replicaA.request(new byte[0])).isEqualTo("A".getBytes(UTF_8));
    verify(a).send(any(ProducerRecord.class));
    verify(b).send(any(ProducerRecord.class));
  }

  private static ConsumerRecord<String, byte[]> reply(String id, String text) {
    var record =
        new ConsumerRecord<String, byte[]>(SearchExchange.REPLY, 0, 0, null, text.getBytes(UTF_8));
    record.headers().add("correlationId", id.getBytes(UTF_8));
    return record;
  }
}
