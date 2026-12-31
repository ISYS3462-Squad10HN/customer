package io.roomscanner.customer.commerce.adapters.out.kafka;

import static io.roomscanner.customer.commerce.adapters.out.kafka.SecuredBroker.await;
import static io.roomscanner.customer.commerce.adapters.out.kafka.SecuredBroker.client;
import static io.roomscanner.customer.commerce.adapters.out.kafka.SecuredBroker.env;
import static io.roomscanner.customer.commerce.adapters.out.kafka.SecuredBroker.with;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import io.roomscanner.customer.commerce.CommerceDatabaseTest;
import io.roomscanner.customer.commerce.adapters.out.FixtureHotelAccounts;
import io.roomscanner.customer.commerce.adapters.out.RoomListing;
import io.roomscanner.customer.commerce.application.OwnerDecisionService;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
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
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Payout setup over a real broker provisioned by infra/data/kafka.sh. This class plays the Provider
 * Portal and the fixture plays Stripe. See verification/commerce-provider-kafka.md.
 */
@EnabledIfEnvironmentVariable(named = "RUN_PROVIDER_KAFKA", matches = "true")
class ProviderPayoutBrokerTest extends CommerceDatabaseTest {
  private static final String PARTNER = "provider-check";
  private static final String PASSWORD = UUID.randomUUID().toString();
  private static final String RETURN = "https://provider.example/payouts/return";
  private final JsonMapper json = new JsonMapper();
  private final String provider = UUID.randomUUID().toString();

  @Test
  void aProviderSetsUpPayoutsOverARealBroker() throws Exception {
    SecuredBroker.provision(
        PARTNER,
        PASSWORD,
        List.of(
            ProviderPayoutAccounts.REQUEST,
            ProviderMessages.QUOTE_REPLY,
            ProviderMessages.CREATE_REPLY,
            ProviderMessages.STATUS_REPLY,
            ProviderMessages.CANCEL_REPLY,
            ProviderMessages.OUTCOME),
        "rs.");
    var commerce = client("SCRAM-SHA-512", "commerce", env("COMMERCE_PASSWORD"));

    new ApplicationContextRunner()
        .withPropertyValues(
            "spring.profiles.active=commerce,commerce-demo",
            "commerce.stripe.secret-key=",
            "commerce.provider.kafka.enabled=true",
            "commerce.provider.payout-accounts.enabled=true",
            "commerce.provider.payout-accounts.return-url=" + RETURN,
            "commerce.provider.kafka.quote-reply-group=roomscanner.cp.commerce.payout-check",
            "spring.kafka.bootstrap-servers=" + env("KAFKA_BOOTSTRAP"))
        .withPropertyValues(
            commerce.entrySet().stream()
                .filter(entry -> !entry.getKey().equals("bootstrap.servers"))
                .map(entry -> "spring.kafka.properties." + entry.getKey() + "=" + entry.getValue())
                .toArray(String[]::new))
        .withConfiguration(AutoConfigurations.of(KafkaAutoConfiguration.class))
        .withUserConfiguration(
            ProviderKafkaConfiguration.class,
            ProviderPayoutConfiguration.class,
            FixtureHotelAccounts.class)
        .withBean(Clock.class, Clock::systemUTC)
        .withBean(JdbcTemplate.class, () -> jdbc)
        .withBean(TransactionTemplate.class, () -> tx)
        .withBean(RoomListing.class, () -> mock(RoomListing.class))
        .withBean(OwnerDecisionService.class, () -> mock(OwnerDecisionService.class))
        .run(
            context -> {
              assertThat(context).hasNotFailed();
              var listeners = context.getBean(KafkaListenerEndpointRegistry.class);
              await("the request listener", () -> isListening(listeners));
              setUpPayouts();
            });
    commerceCannotPlayTheProvider(commerce);
  }

  private static boolean isListening(KafkaListenerEndpointRegistry listeners) {
    return listeners.getListenerContainers().stream()
        .flatMap(container -> container.getAssignedPartitions().stream())
        .anyMatch(partition -> partition.topic().equals(ProviderPayoutAccounts.REQUEST));
  }

  private void setUpPayouts() throws Exception {
    var login = client("SCRAM-SHA-512", PARTNER, PASSWORD);
    try (var partner =
            new KafkaProducer<>(login, new StringSerializer(), new ByteArraySerializer());
        var replies =
            new KafkaConsumer<>(
                with(login, Map.of("group.id", PARTNER + UUID.randomUUID())),
                new StringDeserializer(),
                new ByteArrayDeserializer())) {
      replies.subscribe(List.of(ProviderPayoutAccounts.REPLY));
      await(
          "the reply assignment",
          () -> {
            replies.poll(Duration.ofMillis(100));
            return !replies.assignment().isEmpty();
          });
      replies.assignment().forEach(replies::position);

      var status = "{\"action\":\"GET_STATUS\",\"providerId\":\"%s\"}".formatted(provider);
      assertThat(state(ask(partner, replies, status))).isEqualTo("NOT_STARTED");

      var refused = ask(partner, replies, setUp("KR"));
      assertThat(refused.path("error").path("errorCode").stringValue())
          .isEqualTo("ERR_PAYOUT_COUNTRY_UNSUPPORTED");

      var opened = ask(partner, replies, setUp("AU"));
      assertThat(state(opened)).isEqualTo("ACTION_REQUIRED");
      assertThat(opened.path("setupLink").path("url").stringValue()).isEqualTo(RETURN);

      assertThat(state(ask(partner, replies, status))).isEqualTo("READY");
    }
  }

  private String setUp(String country) {
    return """
        {"action":"CREATE_SETUP_LINK","providerId":"%s","countryCode":"%s",
         "contactEmail":"hotel-owner@example.com"}"""
        .formatted(provider, country);
  }

  private JsonNode ask(
      KafkaProducer<String, byte[]> partner, KafkaConsumer<String, byte[]> replies, String body)
      throws Exception {
    var correlation = UUID.randomUUID().toString();
    var request =
        new ProducerRecord<>(ProviderPayoutAccounts.REQUEST, provider, body.getBytes(UTF_8));
    request
        .headers()
        .add("correlationId", correlation.getBytes(UTF_8))
        .add("idempotencyKey", ("payout-" + correlation).getBytes(UTF_8))
        .add("replyTo", ProviderPayoutAccounts.REPLY.getBytes(UTF_8))
        .add("sentAt", Instant.now().toString().getBytes(UTF_8));
    partner.send(request).get();
    for (int polls = 0; polls < 50; polls++)
      for (var reply : replies.poll(Duration.ofMillis(200)))
        if (correlation.equals(ProviderMessages.correlationId(reply).toString()))
          return json.readTree(reply.value());
    throw new AssertionError("No reply within the ten seconds the partner waits");
  }

  private static String state(JsonNode reply) {
    return reply.path("payoutAccount").path("state").stringValue();
  }

  private static void commerceCannotPlayTheProvider(Map<String, Object> commerce) {
    try (var intruder =
        new KafkaProducer<>(commerce, new StringSerializer(), new ByteArraySerializer())) {
      assertThatThrownBy(
              () ->
                  intruder
                      .send(new ProducerRecord<>(ProviderPayoutAccounts.REQUEST, new byte[0]))
                      .get())
          .hasCauseInstanceOf(TopicAuthorizationException.class);
    }
  }
}
