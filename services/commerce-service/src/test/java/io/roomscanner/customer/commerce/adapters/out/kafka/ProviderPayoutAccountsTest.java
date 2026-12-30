package io.roomscanner.customer.commerce.adapters.out.kafka;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import io.roomscanner.customer.commerce.adapters.out.FixtureHotelAccounts;
import io.roomscanner.customer.commerce.adapters.out.RoomListing;
import io.roomscanner.customer.commerce.adapters.out.StripeHotelAccounts;
import io.roomscanner.customer.commerce.application.HotelAccounts;
import io.roomscanner.customer.commerce.application.HotelAccounts.SetupLink;
import io.roomscanner.customer.commerce.application.HotelAccounts.State;
import io.roomscanner.customer.commerce.application.OwnerDecisionService;
import io.roomscanner.customer.commerce.application.PayoutAccountService;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.KafkaException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.kafka.autoconfigure.KafkaAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Uses the example messages of API contract PR 52. No broker or partner is involved. */
@ExtendWith(OutputCaptureExtension.class)
@SuppressWarnings("unchecked")
class ProviderPayoutAccountsTest {
  private static final String PROVIDER = "0194e08c-8a21-7bd0-8c15-1e33cb4d1011";
  private static final String CORRELATION = "0194e08c-8a21-7bd0-8c15-1e33cb4d0701";
  private static final String EMAIL = "hotel-owner@example.com";
  private static final String SET_UP =
      """
      {"action":"CREATE_SETUP_LINK","providerId":"%s","countryCode":"AU","contactEmail":"%s"}"""
          .formatted(PROVIDER, EMAIL);
  private static final String STATUS =
      "{\"action\":\"GET_STATUS\",\"providerId\":\"" + PROVIDER + "\"}";
  private static final String LINK = "https://setup.example.com/single-use-link";
  private final KafkaTemplate<String, byte[]> kafka = mock(KafkaTemplate.class);
  private final PayoutAccountService accounts = mock(PayoutAccountService.class);
  private final Clock clock = Clock.fixed(Instant.parse("2027-01-05T09:00:01Z"), ZoneOffset.UTC);
  private final ProviderPayoutAccounts exchange =
      new ProviderPayoutAccounts(kafka, accounts, clock);
  private final JsonMapper json = new JsonMapper();

  @BeforeEach
  void brokerAccepts() {
    when(kafka.send(any(ProducerRecord.class))).thenReturn(CompletableFuture.completedFuture(null));
  }

  private static ConsumerRecord<String, byte[]> request(String body, String sentAt) {
    var message =
        new ConsumerRecord<>(ProviderPayoutAccounts.REQUEST, 0, 0L, PROVIDER, body.getBytes(UTF_8));
    message
        .headers()
        .add("correlationId", CORRELATION.getBytes(UTF_8))
        .add("idempotencyKey", "payout-0194e08c-8a21-0701".getBytes(UTF_8))
        .add("replyTo", ProviderPayoutAccounts.REPLY.getBytes(UTF_8))
        .add("sentAt", sentAt.getBytes(UTF_8));
    return message;
  }

  private JsonNode answer(String body, String sentAt) throws InterruptedException {
    exchange.receive(request(body, sentAt));
    var sent = ArgumentCaptor.forClass(ProducerRecord.class);
    verify(kafka).send(sent.capture());
    var reply = (ProducerRecord<String, byte[]>) sent.getValue();
    assertThat(reply.topic()).isEqualTo("rs.cp.pp.payout-account.reply");
    assertThat(reply.key()).isEqualTo(PROVIDER);
    assertThat(new String(reply.headers().lastHeader("correlationId").value(), UTF_8))
        .isEqualTo(CORRELATION);
    return json.readTree(reply.value());
  }

  @Test
  void aClickIsAnsweredWithASingleUseLink() throws Exception {
    when(accounts.setUp(UUID.fromString(PROVIDER), "AU", EMAIL))
        .thenReturn(
            new PayoutAccountService.Setup(
                State.ACTION_REQUIRED, new SetupLink(LINK, Instant.parse("2027-01-05T09:05:01Z"))));

    assertThat(answer(SET_UP, "2027-01-05T09:00:00Z"))
        .isEqualTo(
            json.readTree(
                """
                {"status":"SUCCESS","action":"CREATE_SETUP_LINK","providerId":"%s",
                 "payoutAccount":{"state":"ACTION_REQUIRED","checkedAt":"2027-01-05T09:00:01Z"},
                 "setupLink":{"url":"%s","expiresAt":"2027-01-05T09:05:01Z"},"error":null}"""
                    .formatted(PROVIDER, LINK)));
  }

  @ParameterizedTest
  @EnumSource(State.class)
  void aStatusRequestReportsTheStateWithoutALinkHoweverOldItIs(State state) throws Exception {
    when(accounts.state(UUID.fromString(PROVIDER))).thenReturn(state);

    assertThat(answer(STATUS, "2027-01-05T08:00:00Z"))
        .isEqualTo(
            json.readTree(
                """
                {"status":"SUCCESS","action":"GET_STATUS","providerId":"%s",
                 "payoutAccount":{"state":"%s","checkedAt":"2027-01-05T09:00:01Z"},"error":null}"""
                    .formatted(PROVIDER, state)));
  }

  @Test
  void identifiersAreRepeatedExactlyAsThePartnerWroteThem() throws Exception {
    when(accounts.state(UUID.fromString(PROVIDER))).thenReturn(State.READY);
    var upper = PROVIDER.toUpperCase(java.util.Locale.ROOT);
    var message = request(STATUS.replace(PROVIDER, upper), "2027-01-05T09:00:00Z");
    message.headers().remove("correlationId");
    message
        .headers()
        .add("correlationId", CORRELATION.toUpperCase(java.util.Locale.ROOT).getBytes(UTF_8));

    exchange.receive(message);

    var sent = ArgumentCaptor.forClass(ProducerRecord.class);
    verify(kafka).send(sent.capture());
    var reply = (ProducerRecord<String, byte[]>) sent.getValue();
    assertThat(reply.key()).isEqualTo(upper);
    assertThat(json.readTree(reply.value()).path("providerId").stringValue()).isEqualTo(upper);
    assertThat(new String(reply.headers().lastHeader("correlationId").value(), UTF_8))
        .isEqualTo(CORRELATION.toUpperCase(java.util.Locale.ROOT));
  }

  private static void isFailure(JsonNode reply, String code) {
    assertThat(reply.path("status").stringValue()).isEqualTo("FAILURE");
    assertThat(reply.path("payoutAccount").isNull()).isTrue();
    assertThat(reply.has("setupLink")).isFalse();
    assertThat(reply.path("error").path("errorCode").stringValue()).isEqualTo(code);
    assertThat(reply.toString()).doesNotContain(EMAIL);
  }

  @Test
  void aLateClickGetsNoLink() throws Exception {
    isFailure(answer(SET_UP, "2027-01-05T08:59:00Z"), "ERR_REQUEST_EXPIRED");
    verifyNoInteractions(accounts);
  }

  @Test
  void aCountryThatCannotBePaidIsNamedAsTheReason() throws Exception {
    when(accounts.setUp(any(), any(), any()))
        .thenThrow(mock(PayoutAccountService.UnsupportedCountry.class));
    isFailure(answer(SET_UP, "2027-01-05T09:00:00Z"), "ERR_PAYOUT_COUNTRY_UNSUPPORTED");
  }

  @Test
  void anUnknownResultIsUnavailableAndNothingPrivateIsLogged(CapturedOutput output)
      throws Exception {
    when(accounts.setUp(any(), any(), any()))
        .thenThrow(new IllegalStateException(EMAIL + " " + LINK));

    isFailure(answer(SET_UP, "2027-01-05T09:00:00Z"), "ERR_PAYOUT_PROVIDER_UNAVAILABLE");

    assertThat(output.getAll()).contains(CORRELATION).doesNotContain(EMAIL, LINK);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "",
        "not json",
        "[]",
        "{\"action\":\"GET_STATUS\"}",
        "{\"action\":\"GET_STATUS\",\"providerId\":\"not-a-uuid\"}",
        "{\"action\":\"GET_STATUS\",\"providerId\":\"1-1-1-1-1\"}",
        "{\"action\":\"GET_STATUS\",\"providerId\":\"prv-9f8a2c10-4b1e-4d9a-8c31-001122334455\"}",
        "{\"action\":\"CREATE_SETUP_LINK\",\"providerId\":\"prv-9f8a2c10-4b1e-4d9a-8c31-001122334455\",\"countryCode\":\"AU\",\"contactEmail\":\"hotel-owner@example.com\"}",
        "{\"action\":\"DELETE\",\"providerId\":\"0194e08c-8a21-7bd0-8c15-1e33cb4d1011\"}",
        "{\"action\":\"GET_STATUS\",\"providerId\":\"0194e08c-8a21-7bd0-8c15-1e33cb4d1011\",\"countryCode\":\"AU\"}",
        "{\"action\":\"CREATE_SETUP_LINK\",\"providerId\":\"0194e08c-8a21-7bd0-8c15-1e33cb4d1011\",\"countryCode\":\"AU\"}",
        "{\"action\":\"CREATE_SETUP_LINK\",\"providerId\":\"0194e08c-8a21-7bd0-8c15-1e33cb4d1011\",\"countryCode\":\"au\",\"contactEmail\":\"hotel-owner@example.com\"}",
        "{\"action\":\"CREATE_SETUP_LINK\",\"providerId\":\"0194e08c-8a21-7bd0-8c15-1e33cb4d1011\",\"countryCode\":\"AU\",\"contactEmail\":\"hotel owner\"}"
      })
  void anUnusableRequestIsDroppedWithoutAnAnswer(String body, CapturedOutput output)
      throws Exception {
    exchange.receive(request(body, "2027-01-05T09:00:00Z"));

    verifyNoInteractions(kafka, accounts);
    assertThat(output.getAll()).contains("dropped").doesNotContain(EMAIL);
  }

  @Test
  void aRequestWithoutUsableHeadersIsDropped() throws Exception {
    exchange.receive(request(STATUS, "yesterday"));
    for (var header : new String[] {"correlationId", "replyTo", "sentAt"}) {
      var message = request(STATUS, "2027-01-05T09:00:00Z");
      message.headers().remove(header);
      exchange.receive(message);
    }
    verifyNoInteractions(kafka, accounts);
  }

  @Test
  void aReplyTheBrokerRefusesIsLeftForThePartnerToAskAgain(CapturedOutput output) throws Exception {
    when(accounts.state(any())).thenReturn(State.READY);
    when(kafka.send(any(ProducerRecord.class))).thenThrow(new KafkaException("down"));

    exchange.receive(request(STATUS, "2027-01-05T09:00:00Z"));

    assertThat(output.getAll()).contains("not delivered");
  }

  private final ApplicationContextRunner app =
      new ApplicationContextRunner()
          .withConfiguration(AutoConfigurations.of(KafkaAutoConfiguration.class))
          .withUserConfiguration(
              ProviderKafkaConfiguration.class,
              ProviderPayoutConfiguration.class,
              StripeHotelAccounts.class,
              FixtureHotelAccounts.class)
          .withBean(RoomListing.class, () -> new RoomListing("http://localhost"))
          .withBean(Clock.class, Clock::systemUTC)
          .withBean(JdbcTemplate.class, () -> mock(JdbcTemplate.class))
          .withBean(TransactionTemplate.class, () -> mock(TransactionTemplate.class))
          .withBean(OwnerDecisionService.class, () -> mock(OwnerDecisionService.class))
          .withPropertyValues(
              "spring.profiles.active=commerce,commerce-demo",
              "commerce.provider.kafka.enabled=true",
              "commerce.provider.kafka.quote-reply-group=roomscanner.cp.commerce.quote-1",
              "spring.kafka.properties.security.protocol=SASL_SSL",
              "spring.kafka.listener.auto-startup=false",
              "commerce.stripe.secret-key=",
              "commerce.provider.payout-accounts.return-url=https://provider.example/return",
              "commerce.provider.payout-accounts.refresh-url=https://provider.example/expired");

  @Test
  void theExchangeIsOffUntilItIsTurnedOnAndUsesStripeOnlyWithAKey() {
    app.run(
        context -> {
          assertThat(context).hasNotFailed();
          assertThat(context).doesNotHaveBean(ProviderPayoutAccounts.class);
          assertThat(context).doesNotHaveBean(HotelAccounts.class);
        });
    var on = app.withPropertyValues("commerce.provider.payout-accounts.enabled=true");
    on.run(
        context -> {
          assertThat(context).hasSingleBean(ProviderPayoutAccounts.class);
          assertThat(context).hasSingleBean(FixtureHotelAccounts.class);
          var containers =
              context.getBean(KafkaListenerEndpointRegistry.class).getListenerContainers();
          assertThat(containers)
              .filteredOn(
                  each ->
                      List.of(each.getContainerProperties().getTopics())
                          .contains(ProviderPayoutAccounts.REQUEST))
              .singleElement()
              .satisfies(
                  each ->
                      assertThat(each.getContainerProperties().getKafkaConsumerProperties())
                          .containsEntry("max.poll.records", "1"));
        });
    on.withPropertyValues("commerce.stripe.secret-key=sk_test_local")
        .run(context -> assertThat(context).hasSingleBean(StripeHotelAccounts.class));
    on.withPropertyValues("commerce.provider.payout-accounts.return-url=")
        .run(
            context ->
                assertThat(context.getStartupFailure())
                    .rootCause()
                    .hasMessageContaining("return-url"));
  }
}
