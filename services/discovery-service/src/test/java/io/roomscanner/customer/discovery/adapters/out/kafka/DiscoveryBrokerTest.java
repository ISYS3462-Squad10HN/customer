package io.roomscanner.customer.discovery.adapters.out.kafka;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.*;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import org.apache.kafka.clients.consumer.*;
import org.apache.kafka.clients.producer.*;
import org.apache.kafka.common.errors.TopicAuthorizationException;
import org.apache.kafka.common.serialization.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.kafka.autoconfigure.KafkaAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.kafka.listener.MessageListenerContainer;

/** Real TLS broker, two independent listener contexts and a synthetic request/reply peer. */
@EnabledIfEnvironmentVariable(named = "DISCOVERY_REPLAY", matches = "disposable")
class DiscoveryBrokerTest {
  private static Map<String, Object> connection(String user, String password) {
    return Map.of(
        "bootstrap.servers",
        "kafka:9092",
        "security.protocol",
        "SASL_SSL",
        "ssl.truststore.type",
        "PEM",
        "ssl.truststore.location",
        "/tls/ca.crt",
        "sasl.mechanism",
        "SCRAM-SHA-512",
        "sasl.jaas.config",
        "org.apache.kafka.common.security.scram.ScramLoginModule required username=\""
            + user
            + "\" password=\""
            + Objects.requireNonNull(System.getenv(password))
            + "\";");
  }

  private static ApplicationContextRunner replica(String suffix) {
    var properties =
        connection("discovery", "DISCOVERY_PASSWORD").entrySet().stream()
            .map(e -> "spring.kafka.properties[" + e.getKey() + "]=" + e.getValue())
            .toArray(String[]::new);
    return new ApplicationContextRunner()
        .withConfiguration(AutoConfigurations.of(KafkaAutoConfiguration.class))
        .withUserConfiguration(SearchKafkaConfiguration.class)
        .withPropertyValues(properties)
        .withPropertyValues(
            "spring.kafka.bootstrap-servers=kafka:9092",
            "discovery.catalogue.enabled=true",
            "discovery.catalogue.reply-group=roomscanner.cp.discovery.replay-" + suffix);
  }

  private static void ready(ReplyAssignment gate, MessageListenerContainer container) {
    await()
        .atMost(Duration.ofSeconds(30))
        .untilAsserted(
            () -> {
              assertThat(container.getAssignedPartitions()).hasSize(3);
              assertThat(gate.ready(SearchExchange.REPLY)).isTrue();
            });
  }

  @Test
  void twoReplicasCorrelateReversedRepliesAndRecoverAfterReplacement() throws Exception {
    var peer = new HashMap<>(connection("search-check", "SEARCH_CHECK_PASSWORD"));
    peer.put("group.id", "search-check");
    peer.put("enable.auto.commit", false);
    peer.put("auto.offset.reset", "latest");
    try (var reader =
            new KafkaConsumer<>(peer, new StringDeserializer(), new ByteArrayDeserializer());
        var writer =
            new KafkaProducer<>(
                connection("search-check", "SEARCH_CHECK_PASSWORD"),
                new StringSerializer(),
                new ByteArraySerializer());
        var pool = Executors.newFixedThreadPool(2)) {
      reader.subscribe(List.of(SearchExchange.REQUEST));
      await()
          .pollInSameThread()
          .atMost(Duration.ofSeconds(30))
          .until(
              () -> {
                reader.poll(Duration.ofMillis(200));
                return reader.assignment().size() == 3;
              });
      for (var tp : reader.assignment()) reader.position(tp, Duration.ofSeconds(5));
      writer.partitionsFor(SearchExchange.REPLY);
      replica("a").run(a -> replica("b").run(b -> exercise(a, b, reader, writer, pool)));
    }
    try (var producer =
        new KafkaProducer<>(
            connection("discovery", "DISCOVERY_PASSWORD"),
            new StringSerializer(),
            new ByteArraySerializer())) {
      assertThatThrownBy(
              () ->
                  producer
                      .send(new ProducerRecord<>(SearchExchange.REPLY, "denied", new byte[0]))
                      .get(10, TimeUnit.SECONDS))
          .hasRootCauseInstanceOf(TopicAuthorizationException.class);
    }
  }

  private static void exercise(
      org.springframework.context.ApplicationContext a,
      org.springframework.context.ApplicationContext b,
      KafkaConsumer<String, byte[]> reader,
      KafkaProducer<String, byte[]> writer,
      ExecutorService pool)
      throws Exception {
    var first = a.getBean(SearchExchange.class);
    var second = b.getBean(SearchExchange.class);
    var gate = a.getBean(ReplyAssignment.class);
    var listener =
        a.getBean(KafkaListenerEndpointRegistry.class).getListenerContainers().iterator().next();
    var other =
        b.getBean(KafkaListenerEndpointRegistry.class).getListenerContainers().iterator().next();
    assertThat(listener.getGroupId()).isNotEqualTo(other.getGroupId());
    ready(gate, listener);
    ready(b.getBean(ReplyAssignment.class), other);
    var left = pool.submit(() -> first.request("left".getBytes(UTF_8)));
    var right = pool.submit(() -> second.request("right".getBytes(UTF_8)));
    var pair = receive(reader, 2);
    assertThat(pair.keySet()).containsExactlyInAnyOrder("left", "right");
    var reversed = new ArrayList<>(pair.values());
    Collections.reverse(reversed);
    for (var record : reversed) respond(writer, record);
    assertThat(left.get(10, TimeUnit.SECONDS)).isEqualTo("left".getBytes(UTF_8));
    assertThat(right.get(10, TimeUnit.SECONDS)).isEqualTo("right".getBytes(UTF_8));

    // Withhold the first reply. The transport must resend with the same
    // identity.
    var retry = pool.submit(() -> second.request("retry".getBytes(UTF_8)));
    var missed = receive(reader, 1).get("retry");
    var repeated = receive(reader, 1).get("retry");
    assertThat(repeated.key()).isEqualTo(missed.key());
    for (String name : List.of("correlationId", "idempotencyKey", "sentAt")) {
      assertThat(repeated.headers().lastHeader(name).value())
          .isEqualTo(missed.headers().lastHeader(name).value());
    }
    respond(writer, repeated);
    assertThat(retry.get(10, TimeUnit.SECONDS)).isEqualTo("retry".getBytes(UTF_8));

    listener.stop();
    assertThat(gate.ready(SearchExchange.REPLY)).isFalse();
    assertThatThrownBy(() -> first.request("stopped".getBytes(UTF_8)))
        .isInstanceOf(TimeoutException.class);
    assertThat(b.getBean(ReplyAssignment.class).ready(SearchExchange.REPLY)).isTrue();
    listener.start();
    ready(gate, listener);
    var next = pool.submit(() -> first.request("fresh".getBytes(UTF_8)));
    var request = receive(reader, 1).get("fresh");
    respond(writer, missed);
    respond(writer, request);
    assertThat(next.get(10, TimeUnit.SECONDS)).isEqualTo("fresh".getBytes(UTF_8));
  }

  private static Map<String, ConsumerRecord<String, byte[]>> receive(
      KafkaConsumer<String, byte[]> reader, int count) {
    var seen = new LinkedHashMap<String, ConsumerRecord<String, byte[]>>();
    long stop = System.nanoTime() + TimeUnit.SECONDS.toNanos(7);
    while (seen.size() < count && stop - System.nanoTime() > 0) {
      for (var msg : reader.poll(Duration.ofMillis(200))) {
        var key = new String(msg.value(), UTF_8);
        assertThat(msg.headers().lastHeader("correlationId").value())
            .isEqualTo(msg.key().getBytes(UTF_8));
        assertThat(msg.headers().lastHeader("replyTo").value())
            .isEqualTo(SearchExchange.REPLY.getBytes(UTF_8));
        var previous = seen.put(key, msg);
        if (previous != null) assertThat(msg.key()).isEqualTo(previous.key());
      }
    }
    assertThat(seen).hasSize(count);
    return seen;
  }

  private static void respond(
      KafkaProducer<String, byte[]> writer, ConsumerRecord<String, byte[]> request)
      throws Exception {
    var response = new ProducerRecord<>(SearchExchange.REPLY, request.key(), request.value());
    response.headers().add("correlationId", request.headers().lastHeader("correlationId").value());
    writer.send(response).get(5, TimeUnit.SECONDS);
  }
}
