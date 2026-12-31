package io.roomscanner.customer.commerce.adapters.out.kafka;

import static io.roomscanner.customer.commerce.adapters.out.kafka.SecuredBroker.await;
import static io.roomscanner.customer.commerce.adapters.out.kafka.SecuredBroker.client;
import static io.roomscanner.customer.commerce.adapters.out.kafka.SecuredBroker.env;
import static io.roomscanner.customer.commerce.adapters.out.kafka.SecuredBroker.with;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.errors.TopicAuthorizationException;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/** The booking topic's permissions on a real broker provisioned by infra/data/kafka.sh. */
@EnabledIfEnvironmentVariable(named = "RUN_EVIDENCE_KAFKA", matches = "true")
class ReviewEvidenceBrokerTest {
  @Test
  void onlyCommerceWritesWhatReviewsReads() throws Exception {
    var commerce = client("SCRAM-SHA-512", "commerce", env("COMMERCE_PASSWORD"));
    var review = client("SCRAM-SHA-512", "review", env("REVIEW_PASSWORD"));
    var order = UUID.randomUUID().toString();
    var record = new ProducerRecord<>(ReviewEvidenceDispatcher.TOPIC, order, new byte[] {1});
    try (var writer =
            new KafkaProducer<>(commerce, new StringSerializer(), new ByteArraySerializer());
        var forger =
            new KafkaProducer<>(review, new StringSerializer(), new ByteArraySerializer());
        var reader =
            new KafkaConsumer<>(
                with(
                    review,
                    Map.of(
                        "group.id",
                        "roomscanner.cp.review.check." + order,
                        "auto.offset.reset",
                        "earliest")),
                new StringDeserializer(),
                new ByteArrayDeserializer())) {
      writer.send(record).get();
      reader.subscribe(List.of(ReviewEvidenceDispatcher.TOPIC));
      await(
          "the booking",
          () -> {
            for (var message : reader.poll(Duration.ofMillis(200)))
              if (order.equals(message.key())) return true;
            return false;
          });
      assertThatThrownBy(() -> forger.send(record).get())
          .hasCauseInstanceOf(TopicAuthorizationException.class);
      // Compaction would keep this record forever, so remove it.
      writer.send(new ProducerRecord<>(ReviewEvidenceDispatcher.TOPIC, order, null)).get();
    }
  }
}
