package io.roomscanner.customer.commerce.adapters.out.kafka;

import static io.roomscanner.customer.commerce.adapters.out.kafka.SecuredBroker.await;
import static io.roomscanner.customer.commerce.adapters.out.kafka.SecuredBroker.client;
import static io.roomscanner.customer.commerce.adapters.out.kafka.SecuredBroker.env;
import static io.roomscanner.customer.commerce.adapters.out.kafka.SecuredBroker.with;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.roomscanner.customer.commerce.application.PremiumMembershipService;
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
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.kafka.autoconfigure.KafkaAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;

/**
 * Premium questions over a real broker provisioned by infra/data/kafka.sh. This class asks with the
 * Event Service's own login.
 */
@EnabledIfEnvironmentVariable(named = "RUN_ENTITLEMENT_KAFKA", matches = "true")
class EntitlementKafkaBrokerTest {
  @Test
  void commerceAnswersTheEventServicesLogin() {
    var customer = UUID.randomUUID();
    var memberships = mock(PremiumMembershipService.class);
    when(memberships.read(customer))
        .thenReturn(new PremiumMembershipService.Membership("STANDARD", "ACTIVE", null, null));
    var event = client("SCRAM-SHA-512", "event", env("EVENT_PASSWORD"));
    new ApplicationContextRunner()
        .withConfiguration(AutoConfigurations.of(KafkaAutoConfiguration.class))
        .withUserConfiguration(EntitlementKafkaConfiguration.class)
        .withBean(PremiumMembershipService.class, () -> memberships)
        .withPropertyValues(
            "spring.profiles.active=commerce",
            "commerce.entitlements.enabled=true",
            "spring.kafka.bootstrap-servers=" + env("KAFKA_BOOTSTRAP"))
        .withPropertyValues(
            client("SCRAM-SHA-512", "commerce", env("COMMERCE_PASSWORD")).entrySet().stream()
                .filter(entry -> !entry.getKey().equals("bootstrap.servers"))
                .map(entry -> "spring.kafka.properties[" + entry.getKey() + "]=" + entry.getValue())
                .toArray(String[]::new))
        .run(
            context -> {
              assertThat(context).hasNotFailed();
              var listener =
                  context
                      .getBean(KafkaListenerEndpointRegistry.class)
                      .getListenerContainers()
                      .iterator()
                      .next();
              await("the listener", () -> !listener.getAssignedPartitions().isEmpty());
              var question =
                  new ProducerRecord<>(
                      EntitlementReplies.REQUEST,
                      UUID.randomUUID().toString(),
                      ("{\"version\":1,\"customerId\":\"" + customer + "\"}").getBytes(UTF_8));
              question.headers().add("kafka_correlationId", "abc".getBytes(UTF_8));
              try (var producer =
                      new KafkaProducer<>(
                          event, new StringSerializer(), new ByteArraySerializer());
                  var consumer =
                      new KafkaConsumer<>(
                          with(
                              event,
                              Map.of(
                                  "group.id",
                                  "roomscanner.cp.event.check." + UUID.randomUUID(),
                                  "auto.offset.reset",
                                  "earliest")),
                          new StringDeserializer(),
                          new ByteArrayDeserializer())) {
                consumer.subscribe(List.of(EntitlementReplies.REPLY));
                producer.send(question).get();
                await(
                    "the answer",
                    () -> {
                      for (var reply : consumer.poll(Duration.ofMillis(200)))
                        if (question.key().equals(reply.key())
                            && new String(reply.value(), UTF_8).contains(customer.toString()))
                          return true;
                      return false;
                    });
                assertThatThrownBy(
                        () ->
                            producer
                                .send(
                                    new ProducerRecord<>(
                                        EntitlementReplies.REPLY, "forged", new byte[0]))
                                .get())
                    .hasCauseInstanceOf(TopicAuthorizationException.class);
              }
            });
  }
}
