package io.roomscanner.customer.event.adapters.out.kafka;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.after;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.roomscanner.customer.event.application.EventFavouriteService.EntitlementUnavailable;
import io.roomscanner.customer.event.application.EventFavouriteService.PremiumEntitlements;
import io.roomscanner.customer.event.application.EventFavouriteService.PremiumPeriod;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.kafka.autoconfigure.KafkaAutoConfiguration;
import org.springframework.boot.kafka.autoconfigure.KafkaProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.kafka.KafkaException;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.AbstractMessageListenerContainer;
import org.springframework.kafka.requestreply.ReplyingKafkaTemplate;
import org.springframework.kafka.requestreply.RequestReplyFuture;
import org.springframework.test.util.ReflectionTestUtils;

class KafkaPremiumEntitlementsTest {
  private final UUID customer = UUID.randomUUID();
  private final AtomicReference<ProducerRecord<String, byte[]>> asked = new AtomicReference<>();

  @SuppressWarnings("unchecked")
  private final ReplyingKafkaTemplate<String, byte[], byte[]> kafka =
      mock(ReplyingKafkaTemplate.class);

  private final KafkaPremiumEntitlements entitlements = new KafkaPremiumEntitlements(kafka);

  @BeforeEach
  void listening() throws InterruptedException {
    when(kafka.waitForAssignment(any())).thenReturn(true);
  }

  private void commerceAnswers(String body) {
    when(kafka.sendAndReceive(any(ProducerRecord.class), any(Duration.class)))
        .thenAnswer(
            call -> {
              asked.set(call.getArgument(0));
              var future = new RequestReplyFuture<String, byte[], byte[]>();
              future.complete(
                  new ConsumerRecord<>(
                      KafkaPremiumEntitlements.REPLY,
                      0,
                      0,
                      "key",
                      body == null ? null : body.getBytes(UTF_8)));
              return future;
            });
  }

  private String answer(String period) {
    return "{\"version\":1,\"customerId\":\"" + customer + "\"" + period + "}";
  }

  private void isUnavailable() {
    assertThatThrownBy(() -> entitlements.find(customer))
        .isInstanceOf(EntitlementUnavailable.class);
  }

  @Test
  void commercesPeriodIsReturned() {
    commerceAnswers(
        answer(",\"startsAt\":\"2026-07-01T00:00:00Z\",\"validUntil\":\"2027-07-01T00:00:00Z\""));

    assertThat(entitlements.find(customer))
        .contains(
            new PremiumPeriod(
                Instant.parse("2026-07-01T00:00:00Z"), Instant.parse("2027-07-01T00:00:00Z")));
    assertThat(asked.get().topic()).isEqualTo("roomscanner.cp.event.entitlement.request");
    assertThat(new String(asked.get().value(), UTF_8))
        .contains("\"customerId\":\"" + customer + "\"", "\"version\":1");
    assertThat(asked.get().key()).isNotEqualTo(customer.toString());
  }

  @Test
  void anAnswerWithoutAPeriodMeansNoPremium() {
    commerceAnswers(answer(""));

    assertThat(entitlements.find(customer)).isEmpty();
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        ",\"startsAt\":\"2026-07-01T00:00:00Z\"",
        ",\"validUntil\":\"2027-07-01T00:00:00Z\"",
        ",\"startsAt\":\"2027-07-01T00:00:00Z\",\"validUntil\":\"2026-07-01T00:00:00Z\"",
        ",\"startsAt\":\"yesterday\",\"validUntil\":\"2027-07-01T00:00:00Z\"",
        ",\"tier\":\"PREMIUM\""
      })
  void aDoubtfulPeriodIsNeverRead(String period) {
    commerceAnswers(answer(period));
    isUnavailable();
  }

  @Test
  void anAnswerThatIsNotForThisCustomerIsNeverRead() {
    commerceAnswers(answer("").replace(customer.toString(), UUID.randomUUID().toString()));
    isUnavailable();
    commerceAnswers(answer("").replace(":1,", ":2,"));
    isUnavailable();
    commerceAnswers("not json");
    isUnavailable();
    commerceAnswers("null");
    isUnavailable();
    commerceAnswers(null);
    isUnavailable();
  }

  @Test
  void aBrokerOrCommerceOutageIsUnavailable() throws Exception {
    when(kafka.sendAndReceive(any(ProducerRecord.class), any(Duration.class)))
        .thenAnswer(
            call -> {
              var future = new RequestReplyFuture<String, byte[], byte[]>();
              future.completeExceptionally(new KafkaException("no reply"));
              return future;
            })
        .thenThrow(new KafkaException("broker down"))
        .thenThrow(new IllegalStateException("stopping"));
    isUnavailable();
    isUnavailable();
    isUnavailable();
  }

  /** Joining takes this long, and handing the question to Kafka takes that long. */
  private void slowKafka(Duration joining, Duration sending) throws InterruptedException {
    when(kafka.waitForAssignment(any()))
        .thenAnswer(
            call -> {
              Thread.sleep(joining);
              return true;
            });
    when(kafka.sendAndReceive(any(ProducerRecord.class), any(Duration.class)))
        .thenAnswer(
            call -> {
              Thread.sleep(sending);
              var future = new RequestReplyFuture<String, byte[], byte[]>();
              future.complete(
                  new ConsumerRecord<>(
                      KafkaPremiumEntitlements.REPLY,
                      0,
                      0,
                      "key",
                      answer(
                              ",\"startsAt\":\"2026-07-01T00:00:00Z\",\"validUntil\":\"2027-07-01T00:00:00Z\"")
                          .getBytes(UTF_8)));
              return future;
            });
  }

  /** Written out, so a longer limit in the code fails here. */
  private static final Duration AGREED_LIMIT = Duration.ofSeconds(3);

  /** The timer ends at three seconds. This is only for the waiting thread to run again. */
  private static final Duration WAKE_UP = Duration.ofMillis(100);

  /** Stops the timer before any assertion runs, because loading the assertions also takes time. */
  private Duration timeUntilUnavailable() {
    long start = System.nanoTime();
    try {
      entitlements.find(customer);
    } catch (EntitlementUnavailable expected) {
      return Duration.ofNanos(System.nanoTime() - start);
    }
    throw new AssertionError("An answer came back after the limit");
  }

  @Test
  void aSlowButTimelyAnswerIsAccepted() throws Exception {
    slowKafka(Duration.ofMillis(500), Duration.ofMillis(300));

    assertThat(entitlements.find(customer)).isPresent();
  }

  @Test
  void joiningAndSendingShareOneLimitAndALateAnswerIsRefused() throws Exception {
    slowKafka(Duration.ofMillis(2650), Duration.ofMillis(650));

    assertThat(timeUntilUnavailable()).isBetween(AGREED_LIMIT, AGREED_LIMIT.plus(WAKE_UP));
  }

  @Test
  void aSendThatHangsDoesNotHoldTheCustomer() throws Exception {
    slowKafka(Duration.ZERO, Duration.ofSeconds(30));

    assertThat(timeUntilUnavailable()).isBetween(AGREED_LIMIT, AGREED_LIMIT.plus(WAKE_UP));
  }

  @Test
  void nothingIsAskedOnceTheTimeIsUsedUp() throws Exception {
    // This join ignores being stopped, as a client that is stuck would.
    when(kafka.waitForAssignment(any()))
        .thenAnswer(
            call -> {
              long end = System.nanoTime() + Duration.ofMillis(3100).toNanos();
              while (System.nanoTime() < end) Thread.onSpinWait();
              return true;
            });

    isUnavailable();

    verify(kafka, after(500).never()).sendAndReceive(any(ProducerRecord.class), any());
  }

  @Test
  void aMissingAnswerEndsWithinTheLimit() {
    when(kafka.sendAndReceive(any(ProducerRecord.class), any(Duration.class)))
        .thenReturn(new RequestReplyFuture<>());

    assertThat(timeUntilUnavailable()).isBetween(AGREED_LIMIT, AGREED_LIMIT.plus(WAKE_UP));
  }

  @Test
  void anInterruptedRequestStaysInterrupted() {
    when(kafka.sendAndReceive(any(ProducerRecord.class), any(Duration.class)))
        .thenReturn(new RequestReplyFuture<>());
    Thread.currentThread().interrupt();

    isUnavailable();

    assertThat(Thread.interrupted()).isTrue();
  }

  @Test
  void everyInstanceReadsAllAnswers() {
    var properties = new KafkaProperties();
    properties.getProperties().put("security.protocol", "SASL_SSL");
    var configuration = new EntitlementKafkaConfiguration();
    var producer = configuration.entitlementQuestionProducer(properties);

    var first = configuration.entitlementExchange(properties, producer);
    var second = configuration.entitlementExchange(properties, producer);

    assertThat(replyGroup(first))
        .startsWith("roomscanner.cp.event.entitlement.")
        .isNotEqualTo(replyGroup(second));
  }

  private static String replyGroup(ReplyingKafkaTemplate<String, byte[], byte[]> exchange) {
    var container =
        (AbstractMessageListenerContainer<?, ?>)
            ReflectionTestUtils.getField(exchange, "replyContainer");
    return container.getGroupId();
  }

  @Test
  void nothingIsAskedBeforeThisInstanceListens() throws Exception {
    when(kafka.waitForAssignment(any())).thenReturn(false);

    isUnavailable();

    verify(kafka, never()).sendAndReceive(any(ProducerRecord.class), any(Duration.class));
  }

  @Test
  void theLinkIsOffByDefaultAndNeedsASecureBroker() {
    var app =
        new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(KafkaAutoConfiguration.class))
            .withUserConfiguration(EntitlementKafkaConfiguration.class)
            .withPropertyValues("spring.kafka.listener.auto-startup=false");
    app.run(context -> assertThat(context).doesNotHaveBean(PremiumEntitlements.class));
    var on = app.withPropertyValues("roomscanner.event.entitlements.enabled=true");
    on.run(context -> assertThat(context).hasFailed());
    on.withPropertyValues("spring.kafka.properties.security.protocol=SASL_SSL")
        .run(
            context -> {
              assertThat(context).hasSingleBean(PremiumEntitlements.class);
              // The suggestion exchange still gets Boot's own template.
              assertThat(context.getBean(KafkaTemplate.class))
                  .isNotInstanceOf(ReplyingKafkaTemplate.class);
            });
  }
}
