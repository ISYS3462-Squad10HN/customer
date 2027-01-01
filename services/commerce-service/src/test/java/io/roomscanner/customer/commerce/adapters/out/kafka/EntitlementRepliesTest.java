package io.roomscanner.customer.commerce.adapters.out.kafka;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.roomscanner.customer.commerce.CommerceDatabaseTest;
import io.roomscanner.customer.commerce.Ids;
import io.roomscanner.customer.commerce.adapters.out.CommerceRepository;
import io.roomscanner.customer.commerce.application.BookingPaymentService;
import io.roomscanner.customer.commerce.application.CommerceOutbox;
import io.roomscanner.customer.commerce.application.PremiumCheckoutDestination;
import io.roomscanner.customer.commerce.application.PremiumMembershipService;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.header.internals.RecordHeaders;
import org.apache.kafka.common.record.TimestampType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.kafka.autoconfigure.KafkaAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.kafka.core.KafkaTemplate;

class EntitlementRepliesTest extends CommerceDatabaseTest {
  private static final Instant NOW = Instant.parse("2027-01-15T00:00:00Z");
  private final UUID customer = Ids.next();
  private final Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
  private final PremiumMembershipService memberships =
      new PremiumMembershipService(
          jdbc,
          tx,
          new CommerceRepository(jdbc),
          new CommerceOutbox(jdbc),
          clock,
          new PremiumCheckoutDestination("https://portal.example", false),
          mock(BookingPaymentService.class),
          "");
  private final List<ProducerRecord<String, byte[]>> sent = new ArrayList<>();

  @SuppressWarnings("unchecked")
  private final KafkaTemplate<String, byte[]> kafka = mock(KafkaTemplate.class);

  @BeforeEach
  @SuppressWarnings("unchecked")
  void theBrokerAccepts() {
    when(kafka.send(any(ProducerRecord.class)))
        .thenAnswer(
            call -> {
              sent.add(call.getArgument(0));
              return CompletableFuture.completedFuture(null);
            });
  }

  private void ask(PremiumMembershipService source, String question, Instant asked, String id)
      throws Exception {
    var headers = new RecordHeaders();
    if (id != null) headers.add("kafka_correlationId", id.getBytes(UTF_8));
    new EntitlementReplies(source, kafka, clock)
        .answer(
            new ConsumerRecord<>(
                "roomscanner.cp.event.entitlement.request",
                0,
                0,
                asked.toEpochMilli(),
                TimestampType.CREATE_TIME,
                0,
                0,
                "question-1",
                question == null ? null : question.getBytes(UTF_8),
                headers,
                Optional.empty()));
  }

  private String question() {
    return "{\"version\":1,\"customerId\":\"" + customer + "\"}";
  }

  private String answer() {
    return new String(sent.getLast().value(), UTF_8);
  }

  private void paid(Instant from, Instant until) {
    jdbc.update(
        """
        insert into commerce_payment(id,customer_id,purpose,status,currency,amount_minor,captured_at,valid_until,expired_at)
        values(?,?,'PREMIUM','CAPTURED','USD',10000,?,?,?)
        """,
        Ids.next(),
        customer,
        Timestamp.from(from),
        Timestamp.from(until),
        until.isBefore(NOW) ? Timestamp.from(until) : null);
  }

  @Test
  void theAnswerCarriesTheCustomersLatestPremiumPeriod() throws Exception {
    paid(Instant.parse("2025-06-01T00:00:00Z"), Instant.parse("2026-06-01T00:00:00Z"));
    paid(Instant.parse("2026-07-01T00:00:00Z"), Instant.parse("2027-07-01T00:00:00Z"));

    ask(memberships, question(), NOW, "abc");

    assertThat(sent).hasSize(1);
    assertThat(sent.getFirst().topic()).isEqualTo("roomscanner.cp.commerce.entitlement.reply");
    assertThat(sent.getFirst().key()).isEqualTo("question-1");
    assertThat(sent.getFirst().headers().lastHeader("kafka_correlationId").value())
        .isEqualTo("abc".getBytes(UTF_8));
    assertThat(answer())
        .isEqualTo(
            "{\"version\":1,\"customerId\":\"%s\",\"startsAt\":\"2026-07-01T00:00:00Z\",\"validUntil\":\"2027-07-01T00:00:00Z\"}"
                .formatted(customer));
  }

  @Test
  void aCustomerWhoNeverPaidGetsAnAnswerWithoutAPeriod() throws Exception {
    ask(memberships, question(), NOW, "abc");

    assertThat(answer()).isEqualTo("{\"version\":1,\"customerId\":\"%s\"}".formatted(customer));
  }

  @Test
  void anInvalidOrOldQuestionGetsNoAnswer() throws Exception {
    ask(memberships, question(), NOW, null);
    ask(memberships, question(), NOW.minusSeconds(31), "abc");
    ask(memberships, question().replace(":1,", ":2,"), NOW, "abc");
    ask(memberships, question().replace("}", ",\"email\":\"a@example.com\"}"), NOW, "abc");
    for (var invalid : new String[] {null, "null", "not json", "{\"version\":1}"})
      ask(memberships, invalid, NOW, "abc");

    assertThat(sent).isEmpty();
  }

  @Test
  void aDatabaseOutageGetsNoAnswerInsteadOfNoPremium() throws Exception {
    var down = mock(PremiumMembershipService.class);
    when(down.read(customer)).thenThrow(new DataAccessResourceFailureException("down"));

    ask(down, question(), NOW, "abc");

    assertThat(sent).isEmpty();
  }

  @Test
  void theLinkIsOffByDefaultAndNeedsASecureBroker() {
    var app =
        new ApplicationContextRunner()
            .withPropertyValues(
                "spring.profiles.active=commerce", "spring.kafka.listener.auto-startup=false")
            .withConfiguration(AutoConfigurations.of(KafkaAutoConfiguration.class))
            .withUserConfiguration(EntitlementKafkaConfiguration.class)
            .withBean(PremiumMembershipService.class, () -> memberships);
    app.run(context -> assertThat(context).doesNotHaveBean(EntitlementReplies.class));
    var on = app.withPropertyValues("commerce.entitlements.enabled=true");
    on.run(context -> assertThat(context).hasFailed());
    on.withPropertyValues("spring.kafka.properties.security.protocol=SASL_SSL")
        .run(
            context ->
                assertThat(
                        context
                            .getBean(KafkaListenerEndpointRegistry.class)
                            .getListenerContainers())
                    .singleElement()
                    .satisfies(
                        container ->
                            assertThat(container.getGroupId())
                                .isEqualTo("roomscanner.cp.commerce.entitlement")));
  }
}
