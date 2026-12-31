package io.roomscanner.customer.event.adapters.out.kafka;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.roomscanner.customer.event.application.EventFavouriteService.EntitlementUnavailable;
import io.roomscanner.customer.event.application.EventFavouriteService.PremiumEntitlements;
import io.roomscanner.customer.event.application.EventFavouriteService.PremiumPeriod;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.kafka.autoconfigure.KafkaAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

/**
 * Premium questions over a real broker provisioned by infra/data/kafka.sh. This class answers with
 * Commerce's own login.
 */
@EnabledIfEnvironmentVariable(named = "RUN_ENTITLEMENT_KAFKA", matches = "true")
class EntitlementKafkaBrokerTest {
  private static final String PERIOD =
      ",\"startsAt\":\"2026-07-01T00:00:00Z\",\"validUntil\":\"2027-07-01T00:00:00Z\"";
  private volatile boolean running = true;

  private static Map<String, Object> login(String service) {
    return new HashMap<>(
        Map.of(
            "bootstrap.servers",
            System.getenv("KAFKA_BOOTSTRAP"),
            "security.protocol",
            "SASL_SSL",
            "ssl.truststore.type",
            "PEM",
            "ssl.truststore.location",
            System.getenv("KAFKA_CA"),
            "sasl.mechanism",
            "SCRAM-SHA-512",
            "sasl.jaas.config",
            "org.apache.kafka.common.security.scram.ScramLoginModule required username=\"%s\" password=\"%s\";"
                .formatted(service, System.getenv(service.toUpperCase() + "_PASSWORD"))));
  }

  private void answerAsCommerce(UUID premium) {
    var config = login("commerce");
    config.put("group.id", "roomscanner.cp.commerce.check." + UUID.randomUUID());
    config.put("auto.offset.reset", "earliest");
    try (var questions =
            new KafkaConsumer<>(config, new StringDeserializer(), new ByteArrayDeserializer());
        var answers =
            new KafkaProducer<>(
                login("commerce"), new StringSerializer(), new ByteArraySerializer())) {
      questions.subscribe(List.of(KafkaPremiumEntitlements.REQUEST));
      while (running)
        for (var question : questions.poll(Duration.ofMillis(100))) {
          if (!new String(question.value(), UTF_8).contains(premium.toString())) continue;
          var body = "{\"version\":1,\"customerId\":\"" + premium + "\"" + PERIOD + "}";
          var reply =
              new ProducerRecord<>(
                  KafkaPremiumEntitlements.REPLY, question.key(), body.getBytes(UTF_8));
          reply.headers().add(question.headers().lastHeader("kafka_correlationId"));
          answers.send(reply);
        }
    }
  }

  @Test
  void aQuestionIsAnsweredAndSilenceIsUnavailable() throws Exception {
    var premium = UUID.randomUUID();
    var commerce = Thread.ofVirtual().start(() -> answerAsCommerce(premium));
    var kafka = login("event");
    try {
      new ApplicationContextRunner()
          .withConfiguration(AutoConfigurations.of(KafkaAutoConfiguration.class))
          .withUserConfiguration(EntitlementKafkaConfiguration.class)
          .withPropertyValues(
              "roomscanner.event.entitlements.enabled=true",
              "spring.kafka.bootstrap-servers=" + kafka.remove("bootstrap.servers"))
          .withPropertyValues(
              kafka.entrySet().stream()
                  .map(
                      entry ->
                          "spring.kafka.properties[" + entry.getKey() + "]=" + entry.getValue())
                  .toArray(String[]::new))
          .run(
              context -> {
                assertThat(context).hasNotFailed();
                var entitlements = context.getBean(PremiumEntitlements.class);
                assertThat(firstAnswer(entitlements, premium))
                    .isEqualTo(
                        new PremiumPeriod(
                            Instant.parse("2026-07-01T00:00:00Z"),
                            Instant.parse("2027-07-01T00:00:00Z")));
                assertThatThrownBy(() -> entitlements.find(UUID.randomUUID()))
                    .isInstanceOf(EntitlementUnavailable.class);
              });
    } finally {
      running = false;
      commerce.join();
    }
  }

  /** Both consumers need a moment to join, and until then the answer is "unavailable". */
  private static PremiumPeriod firstAnswer(PremiumEntitlements entitlements, UUID customer) {
    for (int attempt = 1; ; attempt++)
      try {
        return entitlements.find(customer).orElseThrow();
      } catch (EntitlementUnavailable joining) {
        if (attempt == 10) throw joining;
      }
  }
}
