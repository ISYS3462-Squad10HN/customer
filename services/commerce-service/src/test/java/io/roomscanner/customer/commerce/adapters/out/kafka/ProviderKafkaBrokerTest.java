package io.roomscanner.customer.commerce.adapters.out.kafka;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.roomscanner.customer.commerce.CommerceDatabaseTest;
import io.roomscanner.customer.commerce.Ids;
import io.roomscanner.customer.commerce.adapters.out.CommerceRepository;
import io.roomscanner.customer.commerce.adapters.out.RoomListing;
import io.roomscanner.customer.commerce.adapters.out.RoomListing.ListedRoom;
import io.roomscanner.customer.commerce.application.*;
import io.roomscanner.customer.commerce.application.BookingCheckoutService.CheckoutRequest;
import io.roomscanner.customer.commerce.application.BookingCheckoutService.QuoteRequest;
import io.roomscanner.customer.commerce.domain.booking.BookingQuotePolicy.Stay;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.function.BooleanSupplier;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.admin.ScramCredentialInfo;
import org.apache.kafka.clients.admin.ScramMechanism;
import org.apache.kafka.clients.admin.UserScramCredentialUpsertion;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.acl.AccessControlEntry;
import org.apache.kafka.common.acl.AclBinding;
import org.apache.kafka.common.acl.AclOperation;
import org.apache.kafka.common.acl.AclPermissionType;
import org.apache.kafka.common.errors.TopicAuthorizationException;
import org.apache.kafka.common.resource.PatternType;
import org.apache.kafka.common.resource.ResourcePattern;
import org.apache.kafka.common.resource.ResourceType;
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
 * One booking over a real broker provisioned by infra/data/kafka.sh, with TLS, SCRAM and ACLs on.
 * This class plays the Provider Portal under its own login. See
 * verification/commerce-provider-kafka.md.
 */
@EnabledIfEnvironmentVariable(named = "RUN_PROVIDER_KAFKA", matches = "true")
class ProviderKafkaBrokerTest extends CommerceDatabaseTest {
  private static final String PARTNER = "provider-check";
  private static final String PARTNER_PASSWORD = UUID.randomUUID().toString();
  private static final List<String> REPLY_TOPICS =
      List.of(
          ProviderMessages.QUOTE_REPLY,
          ProviderMessages.CREATE_REPLY,
          ProviderMessages.STATUS_REPLY,
          ProviderMessages.CANCEL_REPLY,
          ProviderMessages.OUTCOME);
  private static final List<String> REQUEST_TOPICS =
      List.of(
          "rs.cp.pp.booking-quote.request",
          "rs.cp.pp.booking-create.request",
          "rs.cp.pp.booking-status.request",
          "rs.cp.pp.booking-cancel.request",
          ProviderMessages.SETTLEMENT);

  @Configuration
  @EnableScheduling
  static class Scheduling {}

  private final JsonMapper json = new JsonMapper();
  private final List<ConsumerRecord<String, byte[]>> received = new CopyOnWriteArrayList<>();
  private volatile boolean running = true;

  private static String env(String name) {
    return java.util.Objects.requireNonNull(System.getenv(name), name);
  }

  private static Map<String, Object> client(String mechanism, String user, String password) {
    String module = mechanism.equals("PLAIN") ? "plain.PlainLoginModule" : "scram.ScramLoginModule";
    return Map.of(
        "bootstrap.servers",
        env("KAFKA_BOOTSTRAP"),
        "security.protocol",
        "SASL_SSL",
        "ssl.truststore.type",
        "PEM",
        "ssl.truststore.location",
        env("KAFKA_CA"),
        "sasl.mechanism",
        mechanism,
        "sasl.jaas.config",
        "org.apache.kafka.common.security.%s required username=\"%s\" password=\"%s\";"
            .formatted(module, user, password));
  }

  /** What the Provider Portal's side does for itself: its login, reply topics and permissions. */
  private static void provisionPartner() throws Exception {
    try (var admin = Admin.create(client("PLAIN", "admin", env("DATA_ADMIN_PASSWORD")))) {
      admin
          .alterUserScramCredentials(
              List.of(
                  new UserScramCredentialUpsertion(
                      PARTNER,
                      new ScramCredentialInfo(ScramMechanism.SCRAM_SHA_512, 8192),
                      PARTNER_PASSWORD)))
          .all()
          .get();
      var existing = admin.listTopics().names().get();
      admin
          .createTopics(
              REPLY_TOPICS.stream()
                  .filter(topic -> !existing.contains(topic))
                  .map(topic -> new NewTopic(topic, 3, (short) 1))
                  .toList())
          .all()
          .get();
      admin
          .createAcls(
              List.of(
                  allow(ResourceType.TOPIC, "rs.", AclOperation.READ),
                  allow(ResourceType.TOPIC, "rs.", AclOperation.WRITE),
                  allow(ResourceType.GROUP, PARTNER, AclOperation.READ)))
          .all()
          .get();
    }
  }

  private static AclBinding allow(ResourceType type, String prefix, AclOperation operation) {
    return new AclBinding(
        new ResourcePattern(type, prefix, PatternType.PREFIXED),
        new AccessControlEntry("User:" + PARTNER, "*", operation, AclPermissionType.ALLOW));
  }

  private void consume() {
    try (var consumer =
        new KafkaConsumer<>(
            with(
                client("SCRAM-SHA-512", PARTNER, PARTNER_PASSWORD),
                Map.of("group.id", PARTNER + UUID.randomUUID(), "auto.offset.reset", "earliest")),
            new StringDeserializer(),
            new ByteArrayDeserializer())) {
      var topics = new java.util.ArrayList<>(REQUEST_TOPICS);
      topics.add(ProviderMessages.OUTCOME + ".dlq");
      consumer.subscribe(topics);
      while (running) consumer.poll(Duration.ofMillis(200)).forEach(received::add);
    }
  }

  private static Map<String, Object> with(Map<String, Object> base, Map<String, Object> extra) {
    var all = new java.util.HashMap<>(base);
    all.putAll(extra);
    return all;
  }

  private static void await(String what, BooleanSupplier condition) throws InterruptedException {
    long end = System.nanoTime() + Duration.ofSeconds(30).toNanos();
    while (!condition.getAsBoolean()) {
      if (System.nanoTime() > end) throw new AssertionError("Timed out waiting for " + what);
      Thread.sleep(50);
    }
  }

  private List<ConsumerRecord<String, byte[]>> on(String topic, String order) {
    return received.stream()
        .filter(message -> message.topic().equals(topic) && order.equals(message.key()))
        .toList();
  }

  private static void send(
      KafkaProducer<String, byte[]> partner,
      String topic,
      String order,
      ConsumerRecord<String, byte[]> request,
      String body)
      throws ExecutionException, InterruptedException {
    var message = new ProducerRecord<>(topic, order, body.formatted(order).getBytes(UTF_8));
    if (request != null)
      message.headers().add("correlationId", request.headers().lastHeader("correlationId").value());
    if (topic.equals(ProviderMessages.OUTCOME)) {
      message
          .headers()
          .add("eventId", UUID.nameUUIDFromBytes(message.value()).toString().getBytes(UTF_8));
      message.headers().add("occurredAt", "2026-12-23T00:00:00Z".getBytes(UTF_8));
    }
    partner.send(message).get();
  }

  @Test
  void aBookingSurvivesLostMessagesAndSettlesOverARealBroker() throws Exception {
    provisionPartner();
    var processor = mock(DemoPaymentProcessor.class);
    var captured = new PaymentPort.Result("SUCCESS", "pi", "platform", "USD", 11475, Instant.now());
    when(processor.account()).thenReturn("platform");
    when(processor.capture(any(), anyString(), anyString(), anyLong())).thenReturn(captured);
    when(processor.settle(any(), anyString(), anyString(), anyString(), anyLong()))
        .thenReturn(captured);
    var clock = Clock.systemUTC();
    var outbox = new CommerceOutbox(jdbc);
    var settlement = new SettlementService(jdbc, tx, processor, outbox, clock);
    var decisions =
        new OwnerDecisionService(jdbc, new BookingOutcomeService(jdbc, tx, settlement, outbox));
    var listing = mock(RoomListing.class);
    when(listing.find(any())).thenReturn(new ListedRoom("Hotel", "Twin", null, null, null));
    var commerce = client("SCRAM-SHA-512", "commerce", env("COMMERCE_PASSWORD"));

    new ApplicationContextRunner()
        .withPropertyValues(
            "spring.profiles.active=commerce,commerce-demo",
            "commerce.provider.kafka.enabled=true",
            "commerce.provider.kafka.quote-reply-group=roomscanner.cp.commerce.quote-check",
            "spring.kafka.bootstrap-servers=" + env("KAFKA_BOOTSTRAP"))
        .withPropertyValues(
            commerce.entrySet().stream()
                .filter(entry -> !entry.getKey().equals("bootstrap.servers"))
                .map(entry -> "spring.kafka.properties." + entry.getKey() + "=" + entry.getValue())
                .toArray(String[]::new))
        .withConfiguration(AutoConfigurations.of(KafkaAutoConfiguration.class))
        .withUserConfiguration(ProviderKafkaConfiguration.class, Scheduling.class)
        .withBean(JdbcTemplate.class, () -> jdbc)
        .withBean(TransactionTemplate.class, () -> tx)
        .withBean(RoomListing.class, () -> listing)
        .withBean(OwnerDecisionService.class, () -> decisions)
        .run(
            context -> {
              assertThat(context).hasNotFailed();
              var checkout =
                  new BookingCheckoutService(
                      new CommerceRepository(jdbc),
                      context.getBean(OwnerQuotes.class),
                      mock(PremiumMembershipService.class),
                      new BookingPaymentService(jdbc, tx, processor, outbox, clock),
                      tx,
                      clock);
              var partnerInbox = Thread.ofPlatform().start(this::consume);
              try (var partner =
                  new KafkaProducer<>(
                      client("SCRAM-SHA-512", PARTNER, PARTNER_PASSWORD),
                      new StringSerializer(),
                      new ByteArraySerializer())) {
                await(
                    "the quote reply group is positioned",
                    context.getBean(ProviderQuoteAssignment.class)::ready);
                bookOnce(checkout, partner);
              } finally {
                running = false;
                partnerInbox.join();
              }
            });
    commerceCannotForgeAPartnerReply(commerce);
  }

  private void bookOnce(BookingCheckoutService checkout, KafkaProducer<String, byte[]> partner)
      throws Exception {
    var customer = Ids.next();
    var stay =
        new Stay(
            Ids.next(),
            Ids.next(),
            "JP-TYO",
            LocalDate.now().plusDays(20),
            LocalDate.now().plusDays(22),
            1,
            2,
            0);
    var expires = Instant.now().plusSeconds(600);
    var quoted =
        """
        {"orderId":"%%s","status":"QUOTED","quoteId":"quote-1","amountMinor":11475,"currency":"USD",
         "appliedDiscountId":null,"discountAmountMinor":0,"expiresAt":"%s"}"""
            .formatted(expires);
    var answers = new QuoteAnswers(partner, quoted);
    var answering = Thread.ofPlatform().start(answers);
    try {
      var price =
          checkout.quote(customer, "quote-key-0000001", new QuoteRequest(stay, null, null, false));
      assertThat(answers.ignored).as("the first quote was lost, so it was resent").isTrue();
      var result =
          checkout.checkout(
              customer,
              "pay-key-000000001",
              new CheckoutRequest(stay, null, price.quoteId(), "demo_success"));
      String order = result.bookingId().toString();
      String createTopic = "rs.cp.pp.booking-create.request";

      await("the first create", () -> on(createTopic, order).size() == 1);
      await(
          "a status check instead of a blind resend",
          () -> on("rs.cp.pp.booking-status.request", order).size() == 1);
      assertThat(on(createTopic, order)).hasSize(1);
      send(
          partner,
          ProviderMessages.STATUS_REPLY,
          order,
          on("rs.cp.pp.booking-status.request", order).getFirst(),
          "{\"orderId\":\"%s\",\"result\":\"UNKNOWN\"}");
      await("the resent create", () -> on(createTopic, order).size() == 2);
      var creates = on(createTopic, order);
      assertThat(creates.getLast().value()).isEqualTo(creates.getFirst().value());
      assertThat(creates.getLast().headers()).isEqualTo(creates.getFirst().headers());
      send(
          partner,
          ProviderMessages.CREATE_REPLY,
          order,
          creates.getLast(),
          "{\"orderId\":\"%s\",\"bookingId\":\"bkg-1\",\"bookingStatus\":\"PENDING_APPROVAL\",\"revision\":1}");
      await("approval pending", () -> status().equals("PENDING_APPROVAL"));

      send(partner, ProviderMessages.OUTCOME, order, null, "not json for %s");
      String confirmed =
          """
          {"originSquadId":"SQUAD-10","orderId":"%s","bookingId":"bkg-1","revision":2,
           "bookingStatus":"CONFIRMED","decidedAt":"2026-12-23T00:00:00Z","paymentDecision":
           {"action":"RELEASE","paymentActionId":"act-1","amountMinor":11475,"currency":"USD"}}""";
      send(partner, ProviderMessages.OUTCOME, order, null, confirmed);
      send(partner, ProviderMessages.OUTCOME, order, null, confirmed);
      await("the confirmation behind the broken message", () -> status().equals("CONFIRMED"));
      await(
          "the broken message kept aside",
          () -> on("rs.pp.cp.booking-outcome.dlq", order).size() == 1);
      await(
          "the settlement report",
          () ->
              on(ProviderMessages.SETTLEMENT, order).stream()
                  .map(message -> json.readTree(message.value()))
                  .anyMatch(ProviderKafkaBrokerTest::released));
    } finally {
      answers.stopped = true;
      answering.join();
    }
  }

  private static boolean released(JsonNode report) {
    return report.get("paymentActionId").asString().equals("act-1")
        && report.get("bookingId").asString().equals("bkg-1")
        && report.get("releaseResult").get("status").asString().equals("SUCCEEDED");
  }

  private String status() {
    return jdbc.queryForObject("select status from commerce_booking", String.class);
  }

  /** Loses the first quote request, then answers every later one. */
  private final class QuoteAnswers implements Runnable {
    private final KafkaProducer<String, byte[]> partner;
    private final String quoted;
    private volatile boolean ignored;
    private volatile boolean stopped;

    private QuoteAnswers(KafkaProducer<String, byte[]> partner, String quoted) {
      this.partner = partner;
      this.quoted = quoted;
    }

    @Override
    public void run() {
      int next = 0;
      try {
        while (!stopped) {
          var requests =
              received.stream()
                  .filter(message -> message.topic().equals("rs.cp.pp.booking-quote.request"))
                  .filter(message -> message.timestamp() >= started)
                  .toList();
          for (; next < requests.size(); next++) {
            var request = requests.get(next);
            if (next == 0) ignored = true;
            else send(partner, ProviderMessages.QUOTE_REPLY, request.key(), request, quoted);
          }
          Thread.sleep(20);
        }
      } catch (ExecutionException | InterruptedException failure) {
        throw new IllegalStateException(failure);
      }
    }
  }

  private final long started = System.currentTimeMillis();

  private static void commerceCannotForgeAPartnerReply(Map<String, Object> commerce) {
    try (var producer =
        new KafkaProducer<>(commerce, new StringSerializer(), new ByteArraySerializer())) {
      assertThatThrownBy(
              () ->
                  producer
                      .send(new ProducerRecord<>(ProviderMessages.OUTCOME, "x", new byte[0]))
                      .get())
          .hasCauseInstanceOf(TopicAuthorizationException.class);
    }
  }
}
