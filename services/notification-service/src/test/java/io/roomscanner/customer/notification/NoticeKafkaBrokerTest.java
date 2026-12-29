package io.roomscanner.customer.notification;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.roomscanner.customer.notification.adapters.out.NotificationStore;
import io.roomscanner.customer.notification.application.Delivery.Item;
import io.roomscanner.customer.notification.application.Delivery.Kind;
import java.time.Duration;
import java.util.HashMap;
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
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Notices over a real broker provisioned by infra/data/kafka.sh, with TLS, SCRAM and ACLs on. This
 * class writes them with Commerce's own login.
 */
@EnabledIfEnvironmentVariable(named = "RUN_NOTICE_KAFKA", matches = "true")
class NoticeKafkaBrokerTest {
  private static final String TOPIC = "roomscanner.cp.commerce.notice";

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

  private static void send(String service, UUID customer, String message) throws Exception {
    try (var producer =
        new KafkaProducer<>(login(service), new StringSerializer(), new ByteArraySerializer())) {
      producer
          .send(new ProducerRecord<>(TOPIC, customer.toString(), message.getBytes(UTF_8)))
          .get();
    }
  }

  private static boolean wasSetAside(String message) {
    var config = login("notification");
    config.put("group.id", "roomscanner.cp.notification.check." + UUID.randomUUID());
    config.put("auto.offset.reset", "earliest");
    try (var consumer =
        new KafkaConsumer<>(config, new StringDeserializer(), new ByteArrayDeserializer())) {
      consumer.subscribe(List.of(NoticeKafkaConfiguration.REFUSED));
      long end = System.nanoTime() + Duration.ofSeconds(30).toNanos();
      while (System.nanoTime() < end)
        for (var refused : consumer.poll(Duration.ofMillis(200)))
          if (message.equals(new String(refused.value(), UTF_8))) return true;
      return false;
    }
  }

  @Test
  void aNoticeFromCommerceReachesTheInboxAndABadOneIsSetAside() throws Exception {
    var customer = UUID.randomUUID();
    var booking = UUID.randomUUID();
    var refused = "refused-" + UUID.randomUUID();
    var notice =
        "{\"version\":1,\"intentId\":\"%s\",\"recipient\":\"%s\",\"kind\":\"BOOKING_CONFIRMED\",\"bookingId\":\"%s\"}"
            .formatted(UUID.randomUUID(), customer, booking);
    var kafka = login("notification");
    new ApplicationContextRunner()
        .withConfiguration(AutoConfigurations.of(KafkaAutoConfiguration.class))
        .withUserConfiguration(DeliveryConfiguration.class, NoticeKafkaConfiguration.class)
        .withBean(JdbcTemplate.class, () -> new JdbcTemplate(NoticeReceiverTest.migrated()))
        .withPropertyValues(
            "notification.delivery.enabled=true",
            "notification.notices.enabled=true",
            "spring.kafka.bootstrap-servers=" + kafka.remove("bootstrap.servers"))
        .withPropertyValues(
            kafka.entrySet().stream()
                .map(entry -> "spring.kafka.properties[" + entry.getKey() + "]=" + entry.getValue())
                .toArray(String[]::new))
        .run(
            context -> {
              assertThat(context).hasNotFailed();
              send("commerce", customer, refused);
              send("commerce", customer, notice);
              send("commerce", customer, notice);

              var store = context.getBean(NotificationStore.class);
              long end = System.nanoTime() + Duration.ofSeconds(30).toNanos();
              while (store.latest(customer) == 0 && System.nanoTime() < end) Thread.sleep(100);

              assertThat(store.inbox(customer, null, 10).items())
                  .singleElement()
                  .returns(Kind.BOOKING_CONFIRMED, Item::type)
                  .returns(booking, Item::bookingId);
              assertThat(wasSetAside(refused)).isTrue();
              assertThatThrownBy(() -> send("notification", customer, notice))
                  .hasCauseInstanceOf(TopicAuthorizationException.class);
            });
  }
}
