package io.roomscanner.customer.commerce.adapters.out.kafka;

import static io.roomscanner.customer.commerce.adapters.out.kafka.SecuredBroker.await;
import static io.roomscanner.customer.commerce.adapters.out.kafka.SecuredBroker.client;
import static io.roomscanner.customer.commerce.adapters.out.kafka.SecuredBroker.env;
import static io.roomscanner.customer.commerce.adapters.out.kafka.SecuredBroker.with;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.roomscanner.customer.commerce.CommerceDatabaseTest;
import io.roomscanner.customer.commerce.Ids;
import io.roomscanner.customer.commerce.adapters.out.CommerceRepository;
import io.roomscanner.customer.commerce.application.CommerceStore;
import io.roomscanner.customer.commerce.application.PartnerBookings;
import io.roomscanner.customer.commerce.application.PartnerBookings.Guest;
import io.roomscanner.customer.commerce.application.PartnerBookings.Order;
import io.roomscanner.customer.commerce.application.PartnerBookings.QuoteRequest;
import io.roomscanner.customer.commerce.application.PartnerOutcomes;
import io.roomscanner.customer.commerce.domain.booking.BookingQuotePolicy.Stay;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import org.apache.kafka.clients.consumer.ConsumerRecord;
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
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * One PMS stay over a real broker provisioned by infra/data/kafka.sh, with TLS, SCRAM and ACLs on.
 * This class plays the PMS under its own login. See verification/commerce-pms-kafka.md.
 */
@EnabledIfEnvironmentVariable(named = "RUN_PROVIDER_KAFKA", matches = "true")
class PmsKafkaBrokerTest extends CommerceDatabaseTest {
  private static final String PMS = "pms-check";
  private static final String PMS_PASSWORD = UUID.randomUUID().toString();
  private static final List<String> REQUEST_TOPICS =
      List.of(
          PmsExchange.QUOTE.requestTopic,
          PmsExchange.CREATE.requestTopic,
          PmsExchange.CANCEL.requestTopic);
  private static final String DEAD_LETTERS = PmsExchange.OUTCOME + ".dlq";

  @Configuration
  @EnableScheduling
  static class Scheduling {}

  private interface Steps {
    void run(PartnerBookings bookings) throws Exception;
  }

  private final JsonMapper json = new JsonMapper();
  private final UUID customer = Ids.next();
  private final UUID room = Ids.next();
  private final UUID reservation = UUID.randomUUID();
  private final List<ConsumerRecord<String, byte[]>> received = new CopyOnWriteArrayList<>();
  private volatile boolean running = true;

  private void consume() {
    try (var consumer =
        new KafkaConsumer<>(
            with(
                client("SCRAM-SHA-512", PMS, PMS_PASSWORD),
                Map.of("group.id", PMS + UUID.randomUUID(), "auto.offset.reset", "earliest")),
            new StringDeserializer(),
            new ByteArrayDeserializer())) {
      consumer.subscribe(
          List.of(
              REQUEST_TOPICS.get(0), REQUEST_TOPICS.get(1), REQUEST_TOPICS.get(2), DEAD_LETTERS));
      while (running) consumer.poll(Duration.ofMillis(200)).forEach(received::add);
    }
  }

  /** Commerce with the PMS link on. Running it again is a restart on the same database. */
  private void withCommerce(Steps steps) {
    var commerce = client("SCRAM-SHA-512", "commerce", env("COMMERCE_PASSWORD"));
    new ApplicationContextRunner()
        .withPropertyValues(
            "spring.profiles.active=commerce,commerce-demo",
            "commerce.pms.kafka.enabled=true",
            "commerce.pms.return-origin=http://localhost:3000",
            "spring.kafka.bootstrap-servers=" + env("KAFKA_BOOTSTRAP"))
        .withPropertyValues(
            commerce.entrySet().stream()
                .filter(entry -> !entry.getKey().equals("bootstrap.servers"))
                .map(entry -> "spring.kafka.properties." + entry.getKey() + "=" + entry.getValue())
                .toArray(String[]::new))
        .withConfiguration(AutoConfigurations.of(KafkaAutoConfiguration.class))
        .withUserConfiguration(
            PmsKafkaConfiguration.class,
            PartnerBookings.class,
            PartnerOutcomes.class,
            Scheduling.class)
        .withBean(JdbcTemplate.class, () -> jdbc)
        .withBean(TransactionTemplate.class, () -> tx)
        .withBean(CommerceStore.class, () -> new CommerceRepository(jdbc))
        .run(
            context -> {
              assertThat(context).hasNotFailed();
              steps.run(context.getBean(PartnerBookings.class));
            });
  }

  private List<JsonNode> requests(PmsExchange exchange, String key) {
    return received.stream()
        .filter(message -> message.topic().equals(exchange.requestTopic))
        .filter(message -> key.equals(message.key()))
        .map(message -> json.readTree(message.value()))
        .toList();
  }

  private static void send(KafkaProducer<String, byte[]> pms, String topic, String key, String body)
      throws ExecutionException, InterruptedException {
    pms.send(new ProducerRecord<>(topic, key, body.getBytes(UTF_8))).get();
  }

  private static String envelope(String correlationId, String type, String rest) {
    return """
    {"messageId":"%s","correlationId":"%s","type":"%s","version":1,"source":"PMS",
     "squadCode":"SQUAD-10","sentAt":"%s",%s}"""
        .formatted(UUID.randomUUID(), correlationId, type, Instant.now(), rest);
  }

  private static String answer(JsonNode request, String type, String payload) {
    return envelope(
        request.get("correlationId").asString(), type, "\"status\":\"OK\",\"payload\":" + payload);
  }

  private static String outcome(UUID id, String order, String type, String fields) {
    return envelope(
        id.toString(),
        "BookingOutcome",
        """
        "payload":{"outcomeId":"%s","type":"%s","orderId":"%s","pmsBookingId":"pms-1","squadCode":"SQUAD-9",%s}"""
            .formatted(id, type, order, fields));
  }

  private String price() {
    return """
    {"quoteId":"%s","roomId":"%s","squadCode":"SQUAD-9","checkIn":"%s","checkOut":"%s","nights":2,
     "quantity":1,"pricePerNight":{"currency":"USD","value":"60.00"},
     "subtotal":{"currency":"USD","value":"120.00"},"discount":null,
     "total":{"currency":"USD","value":"120.00"},"expiresAt":"%s",
     "payment":{"mode":"OWNER_COLLECTED"},"paymentSessionId":"%s",
     "paymentUrl":"https://www.sandbox.paypal.com/checkoutnow?token=1",
     "cancellationPolicy":"Free cancellation before check-in."}"""
        .formatted(
            UUID.randomUUID(),
            room,
            LocalDate.now().plusDays(20),
            LocalDate.now().plusDays(22),
            Instant.now().plusSeconds(900),
            UUID.randomUUID());
  }

  private static String refund(String status, String version) {
    return """
    {"movement":"OWNER_REFUND","status":"%s","amount":{"currency":"USD","value":"120.00"}%s}"""
        .formatted(status, version);
  }

  @Test
  void aStaySurvivesALostMessageAndARestartOverARealBroker() throws Exception {
    SecuredBroker.provision(PMS, PMS_PASSWORD, REQUEST_TOPICS, "pms.");
    var inbox = Thread.ofPlatform().start(this::consume);
    try (var pms =
        new KafkaProducer<>(
            client("SCRAM-SHA-512", PMS, PMS_PASSWORD),
            new StringSerializer(),
            new ByteArraySerializer())) {
      withCommerce(bookings -> priceAfterALostRequest(bookings, pms));
      withCommerce(bookings -> bookConfirmAndCancel(bookings, pms));
    } finally {
      running = false;
      inbox.join();
    }
    commerceCannotForgeAnOutcome();
  }

  private void priceAfterALostRequest(PartnerBookings bookings, KafkaProducer<String, byte[]> pms)
      throws Exception {
    var stay =
        new Stay(
            Ids.next(),
            room,
            "VN-HAN",
            LocalDate.now().plusDays(20),
            LocalDate.now().plusDays(22),
            1,
            2,
            0);
    var guest = new Guest("Test Guest", "guest@mail.example", "+84901234567", "VN");
    var id =
        bookings
            .quote(customer, "partner-key-000001", new QuoteRequest(stay, "SQUAD-9", guest, null))
            .orderId();
    await(
        "the resent price request", () -> requests(PmsExchange.QUOTE, room.toString()).size() == 2);
    var asked = requests(PmsExchange.QUOTE, room.toString());
    assertThat(asked.getLast().get("payload")).isEqualTo(asked.getFirst().get("payload"));
    assertThat(asked.getLast().get("correlationId"))
        .isEqualTo(asked.getFirst().get("correlationId"));
    send(
        pms,
        PmsExchange.QUOTE_RESPONSE,
        room.toString(),
        answer(asked.getLast(), "Quote", price()));
    await("the price", () -> bookings.get(customer, id).status().equals("QUOTED"));
    bookings.openPayment(customer, id, null);
  }

  private void bookConfirmAndCancel(PartnerBookings bookings, KafkaProducer<String, byte[]> pms)
      throws Exception {
    var id = bookings.list(customer).getFirst().orderId();
    var order = id.toString();
    bookings.paymentReturn(customer, id);
    await("the create", () -> requests(PmsExchange.CREATE, order).size() == 1);
    send(
        pms,
        PmsExchange.CREATE_RESPONSE,
        order,
        answer(
            requests(PmsExchange.CREATE, order).getFirst(),
            "BookingResult",
            """
            {"result":"CREATED","orderId":"%s","pmsBookingId":"pms-1","booking":
             {"bookingId":"%s","orderId":"%s","status":"PENDING_APPROVAL",
              "funds":{"movement":"NONE","status":"NOT_APPLICABLE"}}}"""
                .formatted(order, reservation, order)));
    await("the booking", () -> current(bookings).status().equals("PENDING_APPROVAL"));

    send(pms, PmsExchange.OUTCOME, order, "not json");
    var confirmed =
        outcome(UUID.randomUUID(), order, "BOOKING_CONFIRMED", "\"status\":\"CONFIRMED\"");
    send(pms, PmsExchange.OUTCOME, order, confirmed);
    send(pms, PmsExchange.OUTCOME, order, confirmed);
    await(
        "the confirmation behind the broken message",
        () -> current(bookings).status().equals("CONFIRMED"));
    await(
        "the broken message kept aside",
        () ->
            received.stream()
                .anyMatch(m -> m.topic().equals(DEAD_LETTERS) && order.equals(m.key())));

    bookings.cancel(customer, id, "Plans changed");
    await("the cancellation", () -> requests(PmsExchange.CANCEL, order).size() == 1);
    send(
        pms,
        PmsExchange.CANCEL_RESPONSE,
        order,
        answer(
            requests(PmsExchange.CANCEL, order).getFirst(),
            "CancellationResult",
            "{\"result\":\"CANCELLED\",\"orderId\":\"%s\",\"pmsBookingId\":\"pms-1\",\"booking\":null,\"funds\":%s}"
                .formatted(order, refund("PENDING", ",\"version\":1"))));
    await("the cancelled stay", () -> current(bookings).status().equals("CANCELLED"));
    assertThat(current(bookings).paymentStatus()).isEqualTo("REFUND_PENDING");
    send(
        pms,
        PmsExchange.OUTCOME,
        order,
        outcome(
            UUID.randomUUID(),
            order,
            "FUNDS_UPDATED",
            "\"version\":2,\"funds\":" + refund("SUCCEEDED", "")));
    await("the refund", () -> current(bookings).paymentStatus().equals("REFUNDED"));
    assertThat(requests(PmsExchange.CREATE, order)).hasSize(1);
  }

  private Order current(PartnerBookings bookings) {
    return bookings.list(customer).getFirst();
  }

  private static void commerceCannotForgeAnOutcome() {
    var commerce = client("SCRAM-SHA-512", "commerce", env("COMMERCE_PASSWORD"));
    try (var producer =
        new KafkaProducer<>(commerce, new StringSerializer(), new ByteArraySerializer())) {
      assertThatThrownBy(
              () ->
                  producer.send(new ProducerRecord<>(PmsExchange.OUTCOME, "x", new byte[0])).get())
          .hasCauseInstanceOf(TopicAuthorizationException.class);
    }
  }
}
