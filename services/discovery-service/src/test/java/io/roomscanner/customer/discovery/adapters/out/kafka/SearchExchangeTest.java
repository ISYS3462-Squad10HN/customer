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
  private static ReplyAssignment ready() {
    var assignment = mock(ReplyAssignment.class);
    when(assignment.ready(SearchExchange.REPLY)).thenReturn(true);
    return assignment;
  }

  @Test
  @SuppressWarnings("unchecked")
  void retriesSameRequestAndIgnoresUnrelatedDuplicateAndLateReplies() throws Exception {
    KafkaTemplate<String, byte[]> kafka = mock(KafkaTemplate.class);
    var exchange = new SearchExchange(kafka, ready());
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
    var exchange = new SearchExchange(kafka, ready());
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
    var replicaA = new SearchExchange(a, ready());
    var replicaB = new SearchExchange(b, ready());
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

  @Test
  @SuppressWarnings("unchecked")
  void positionAndFullAssignmentAreRequiredBeforeSending() throws Exception {
    var gate = new ReplyAssignment();
    KafkaTemplate<String, byte[]> transport = mock(KafkaTemplate.class);
    var exchange = new SearchExchange(transport, gate);
    assertThatThrownBy(() -> exchange.request(new byte[0])).isInstanceOf(TimeoutException.class);
    verifyNoInteractions(transport);
    var tp = new org.apache.kafka.common.TopicPartition(SearchExchange.ROOM_REPLY, 0);
    var consumer = mock(org.apache.kafka.clients.consumer.Consumer.class);
    when(consumer.assignment()).thenReturn(java.util.Set.of(tp));
    var partition = mock(org.apache.kafka.common.PartitionInfo.class);
    when(consumer.partitionsFor(eq(tp.topic()), any(java.time.Duration.class)))
        .thenReturn(java.util.List.of(partition, partition));
    gate.onPartitionsAssigned(consumer, java.util.Set.of(tp));
    verify(consumer).position(eq(tp), any(java.time.Duration.class));
    assertThat(gate.ready(tp.topic())).isFalse();
    when(consumer.partitionsFor(eq(tp.topic()), any(java.time.Duration.class)))
        .thenReturn(java.util.List.of(partition));
    gate.onPartitionsAssigned(consumer, java.util.Set.of(tp));
    when(transport.send(any(ProducerRecord.class)))
        .thenAnswer(
            invocation -> {
              ProducerRecord<String, byte[]> record = invocation.getArgument(0);
              exchange.receive(reply(record.key(), "wrong-topic"));
              var response =
                  new ConsumerRecord<String, byte[]>(tp.topic(), 0, 0, null, new byte[] {1});
              response.headers().add("correlationId", record.key().getBytes(UTF_8));
              exchange.receive(response);
              return CompletableFuture.completedFuture(null);
            });
    assertThat(exchange.rooms(new byte[0])).containsExactly(1);
    gate.onPartitionsLost(consumer, java.util.Set.of(tp));
    assertThatThrownBy(() -> exchange.rooms(new byte[0])).isInstanceOf(TimeoutException.class);
    gate.onPartitionsRevokedBeforeCommit(consumer, java.util.Set.of(tp));
    gate.stopped(null);
    assertThat(gate.ready(tp.topic())).isFalse();
  }

  @Test
  @SuppressWarnings("unchecked")
  void pmsCorrelatesEnvelopeInsteadOfUsingThePartitionKey() throws Exception {
    KafkaTemplate<String, byte[]> kafka = mock(KafkaTemplate.class);
    var gate = mock(ReplyAssignment.class);
    String topic = "pms.search.rooms.response";
    when(gate.ready(topic)).thenReturn(true);
    var exchange = new SearchExchange(kafka, gate);
    var id = UUID.randomUUID().toString();
    byte[] payload =
        ProviderCatalogue.JSON.writeValueAsBytes(java.util.Map.of("correlationId", id));
    when(kafka.send(any(ProducerRecord.class)))
        .thenAnswer(
            invocation -> {
              ProducerRecord<String, byte[]> message = invocation.getArgument(0);
              assertThat(message.key()).isEqualTo("provider");
              exchange.receive(new ConsumerRecord<>(topic, 0, 0, "provider", new byte[] {1}));
              exchange.receive(
                  new ConsumerRecord<>(
                      topic,
                      0,
                      0,
                      "wrong-provider",
                      ProviderCatalogue.JSON.writeValueAsBytes(
                          java.util.Map.of("correlationId", id, "other", true))));
              exchange.receive(new ConsumerRecord<>(topic, 0, 0, "provider", payload));
              return CompletableFuture.completedFuture(null);
            });
    assertThat(
            exchange.pms(
                "pms.search.rooms.request",
                topic,
                id,
                "provider",
                new byte[0],
                System.nanoTime() + 1_000_000_000L))
        .isEqualTo(payload);
  }

  @Test
  @SuppressWarnings("unchecked")
  void fullTextSendsOnceAndRequiresTheSearchTopic() throws Exception {
    KafkaTemplate<String, byte[]> kafka = mock(KafkaTemplate.class);
    var exchange = new SearchExchange(kafka, ready());
    when(kafka.send(any(ProducerRecord.class)))
        .thenAnswer(
            call -> {
              ProducerRecord<String, byte[]> request = call.getArgument(0);
              assertThat(request.topic()).isEqualTo(SearchExchange.REQUEST);
              exchange.receive(reply(request.key(), "ranked"));
              return CompletableFuture.completedFuture(null);
            });
    assertThat(exchange.ranked(new byte[0])).isEqualTo("ranked".getBytes(UTF_8));
    verify(kafka).send(any(ProducerRecord.class));
  }

  @Test
  @SuppressWarnings("unchecked")
  void saturatedCatalogueStillLeavesExactCapacity() throws Exception {
    KafkaTemplate<String, byte[]> kafka = mock(KafkaTemplate.class);
    var gate = ready();
    when(gate.ready(SearchExchange.ROOM_REPLY)).thenReturn(true);
    var exchange = new SearchExchange(kafka, gate, () -> 0L);
    var occupied = new AtomicInteger();
    when(kafka.send(any(ProducerRecord.class)))
        .thenAnswer(
            invocation -> {
              ProducerRecord<String, byte[]> record = invocation.getArgument(0);
              if (record.topic().equals(SearchExchange.REQUEST)) {
                exchange.receive(reply(record.key(), "exact"));
              } else {
                // Nest synchronous calls so every outer request still holds its permit.
                if (occupied.incrementAndGet() < 60) {
                  exchange.rooms(new byte[0]);
                } else {
                  assertThatThrownBy(() -> exchange.rooms(new byte[0]))
                      .isInstanceOf(TimeoutException.class);
                  assertThat(exchange.request(new byte[0])).isEqualTo("exact".getBytes(UTF_8));
                }
                var response =
                    new ConsumerRecord<String, byte[]>(
                        SearchExchange.ROOM_REPLY, 0, 0, null, new byte[] {1});
                response.headers().add("correlationId", record.key().getBytes(UTF_8));
                exchange.receive(response);
              }
              return CompletableFuture.completedFuture(null);
            });
    assertThat(exchange.rooms(new byte[0])).containsExactly(1);
    assertThat(occupied.get()).isEqualTo(60);
  }

  @Test
  @SuppressWarnings("unchecked")
  void expiredSendWithCompletedAckAndReplyCannotRetry() {
    KafkaTemplate<String, byte[]> kafka = mock(KafkaTemplate.class);
    var time = new java.util.concurrent.atomic.AtomicLong();
    var exchange = new SearchExchange(kafka, ready(), time::get);
    when(kafka.send(any(ProducerRecord.class)))
        .thenAnswer(
            invocation -> {
              ProducerRecord<String, byte[]> record = invocation.getArgument(0);
              time.set(8_700_000_000L);
              exchange.receive(reply(record.key(), "late"));
              return CompletableFuture.completedFuture(null);
            });
    assertThatThrownBy(() -> exchange.request(new byte[0])).isInstanceOf(TimeoutException.class);
    verify(kafka).send(any(ProducerRecord.class));
  }

  @Test
  @SuppressWarnings("unchecked")
  void pmsRejectsCompletedReplyAtSharedDeadline() {
    KafkaTemplate<String, byte[]> kafka = mock(KafkaTemplate.class);
    var gate = ready();
    String topic = "pms.search.rooms.response";
    when(gate.ready(topic)).thenReturn(true);
    var id = UUID.randomUUID().toString();
    var reads = new AtomicInteger();
    var exchange =
        new SearchExchange(kafka, gate, () -> reads.incrementAndGet() < 5 ? 0L : 1_850_000_000L);
    when(kafka.send(any(ProducerRecord.class)))
        .thenAnswer(
            invocation -> {
              exchange.receive(
                  new ConsumerRecord<>(
                      topic,
                      0,
                      0,
                      "owner",
                      ProviderCatalogue.JSON.writeValueAsBytes(
                          java.util.Map.of("correlationId", id))));
              return CompletableFuture.completedFuture(null);
            });
    assertThatThrownBy(
            () ->
                exchange.pms(
                    "pms.search.rooms.request", topic, id, "owner", new byte[0], 1_850_000_000L))
        .isInstanceOf(TimeoutException.class);
    verify(kafka).send(any(ProducerRecord.class));
  }

  @Test
  @SuppressWarnings("unchecked")
  void pmsSendReturningAfterSharedBudgetCannotUseCompletedReply() {
    KafkaTemplate<String, byte[]> kafka = mock(KafkaTemplate.class);
    var gate = ready();
    String topic = "pms.search.rooms.response";
    when(gate.ready(topic)).thenReturn(true);
    var id = UUID.randomUUID().toString();
    var time = new java.util.concurrent.atomic.AtomicLong();
    var exchange = new SearchExchange(kafka, gate, time::get);
    when(kafka.send(any(ProducerRecord.class)))
        .thenAnswer(
            invocation -> {
              time.set(1_850_000_001L);
              exchange.receive(
                  new ConsumerRecord<>(
                      topic,
                      0,
                      0,
                      "owner",
                      ProviderCatalogue.JSON.writeValueAsBytes(
                          java.util.Map.of("correlationId", id))));
              return CompletableFuture.completedFuture(null);
            });
    assertThatThrownBy(
            () ->
                exchange.pms(
                    "pms.search.rooms.request", topic, id, "owner", new byte[0], 1_850_000_000L))
        .isInstanceOf(TimeoutException.class);
    verify(kafka).send(any(ProducerRecord.class));
  }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(booleans = {true, false})
  @SuppressWarnings("unchecked")
  void timeoutClosesSendsUntilPollRecoversWithoutAnotherRebalance(boolean position)
      throws Exception {
    var now = new java.util.concurrent.atomic.AtomicLong();
    var gate = new ReplyAssignment(now::get);
    var tp = new org.apache.kafka.common.TopicPartition(SearchExchange.REPLY, 0);
    var consumer = mock(org.apache.kafka.clients.consumer.Consumer.class);
    var partitions = java.util.Set.of(tp);
    when(consumer.assignment()).thenReturn(partitions);
    var info = java.util.List.of(mock(org.apache.kafka.common.PartitionInfo.class));
    var duration = java.time.Duration.ofSeconds(2);
    var timeout = new org.apache.kafka.common.errors.TimeoutException("transient");
    when(consumer.partitionsFor(tp.topic(), duration)).thenReturn(info);
    gate.onPartitionsAssigned(consumer, partitions);
    assertThat(gate.ready(tp.topic())).isTrue();
    if (position)
      when(consumer.position(tp, duration)).thenThrow(timeout).thenThrow(timeout).thenReturn(1L);
    else
      when(consumer.partitionsFor(tp.topic(), duration))
          .thenThrow(timeout)
          .thenThrow(timeout)
          .thenReturn(info);
    gate.onPartitionsAssigned(consumer, partitions);
    KafkaTemplate<String, byte[]> transport = mock(KafkaTemplate.class);
    var exchange = new SearchExchange(transport, gate);
    gate.setupThreadState(consumer);
    assertThatThrownBy(() -> exchange.request(new byte[0])).isInstanceOf(TimeoutException.class);
    now.set(1_000_000_000L);
    gate.setupThreadState(consumer);
    assertThat(gate.ready(tp.topic())).isFalse();
    verifyNoInteractions(transport);
    now.set(2_000_000_000L);
    gate.setupThreadState(consumer);
    when(transport.send(any(ProducerRecord.class)))
        .thenAnswer(
            invocation -> {
              ProducerRecord<String, byte[]> record = invocation.getArgument(0);
              exchange.receive(gate.intercept(reply(record.key(), "ok"), consumer));
              return CompletableFuture.completedFuture(null);
            });
    assertThat(exchange.request(new byte[0])).isEqualTo("ok".getBytes(UTF_8));
    when(consumer.position(tp, duration)).thenThrow(timeout);
    gate.onPartitionsAssigned(consumer, partitions);
    gate.onPartitionsLost(consumer, partitions);
    now.set(3_000_000_000L);
    clearInvocations(consumer);
    gate.setupThreadState(consumer);
    verifyNoInteractions(consumer);
    assertThat(gate.ready(tp.topic())).isFalse();
  }
}
