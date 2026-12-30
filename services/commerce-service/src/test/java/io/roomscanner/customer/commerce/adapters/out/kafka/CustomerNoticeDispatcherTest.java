package io.roomscanner.customer.commerce.adapters.out.kafka;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.roomscanner.customer.commerce.CommerceDatabaseTest;
import io.roomscanner.customer.commerce.Ids;
import io.roomscanner.customer.commerce.application.CommerceOutbox;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.kafka.autoconfigure.KafkaAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class CustomerNoticeDispatcherTest extends CommerceDatabaseTest {
  private final UUID customer = Ids.next();
  private final UUID booking = Ids.next();
  private final CommerceOutbox outbox = new CommerceOutbox(jdbc);
  private final List<ProducerRecord<String, byte[]>> sent = new ArrayList<>();

  @SuppressWarnings("unchecked")
  private final KafkaTemplate<String, byte[]> kafka = mock(KafkaTemplate.class);

  private final CustomerNoticeDispatcher notices = new CustomerNoticeDispatcher(jdbc, tx, kafka);

  @BeforeEach
  void aConfirmedBooking() {
    brokerAccepts();
    UUID intent = Ids.next(), quote = Ids.next(), provider = Ids.next(), room = Ids.next();
    jdbc.update(
        "insert into commerce_intent(id,customer_id,current_handle) values(?,?,?)",
        intent,
        customer,
        quote);
    jdbc.update(
        """
        insert into commerce_quote(id,intent_id,customer_id,provider_id,room_id,city_code,check_in,check_out,room_quantity,adults,children,
          owner_quote_id,room_name,premium,repriced,currency,amount_minor,discount_amount_minor,expires_at)
        values(?,?,?,?,?,'JP-TYO','2027-01-15','2027-01-18',1,2,0,'owner-1','room',false,false,'USD',11475,0,now())
        """,
        quote,
        intent,
        customer,
        provider,
        room);
    jdbc.update(
        """
        insert into commerce_booking(id,customer_id,payment_id,quote_id,provider_id,room_id,city_code,check_in,check_out,
           room_quantity,adults,children,room_name,currency,amount_minor,discount_amount_minor,status)
        values(?,?,?,?,?,?,'JP-TYO','2027-01-15','2027-01-18',1,2,0,'room','USD',11475,0,'CONFIRMED')
        """,
        booking,
        customer,
        Ids.next(),
        quote,
        provider,
        room);
  }

  private void brokerAccepts() {
    when(kafka.send(any(ProducerRecord.class)))
        .thenAnswer(
            call -> {
              sent.add(call.getArgument(0));
              return CompletableFuture.completedFuture(null);
            });
  }

  private void record(String kind) {
    outbox.enqueue(kind, booking, booking.toString(), "{}");
  }

  private void bookingIs(String status) {
    jdbc.update("update commerce_booking set status=? where id=?", status, booking);
  }

  private static JsonNode body(ProducerRecord<String, byte[]> message) {
    return new JsonMapper().readTree(message.value());
  }

  private List<String> sentKinds() {
    return sent.stream().map(message -> body(message).get("kind").stringValue()).toList();
  }

  @Test
  void aConfirmationReachesTheCustomerOnceWithoutPrivateDetails() {
    record("BOOKING_CONFIRMED");

    notices.publish();
    notices.publish();

    assertThat(sent).hasSize(1);
    var message = sent.getFirst();
    assertThat(message.topic()).isEqualTo("roomscanner.cp.commerce.notice");
    assertThat(message.key()).isEqualTo(customer.toString());
    var body = body(message);
    assertThat(body.propertyNames())
        .containsExactlyInAnyOrder("version", "intentId", "recipient", "kind", "bookingId");
    assertThat(body.get("version").intValue()).isEqualTo(1);
    assertThat(body.get("recipient").stringValue()).isEqualTo(customer.toString());
    assertThat(body.get("bookingId").stringValue()).isEqualTo(booking.toString());
  }

  @Test
  void aNoticeWaitsForTheBrokerAndRepeatsWithTheSameId() {
    record("BOOKING_CANCELLED");
    when(kafka.send(any(ProducerRecord.class)))
        .thenAnswer(
            call -> {
              sent.add(call.getArgument(0));
              return CompletableFuture.failedFuture(new IllegalStateException("no answer"));
            });

    notices.publish();
    brokerAccepts();
    notices.publish();
    notices.publish();

    assertThat(sent).hasSize(2);
    assertThat(sent.get(1).value()).isEqualTo(sent.get(0).value());
  }

  @Test
  void aConfirmationIsDroppedAfterACancellation() {
    record("BOOKING_CONFIRMED");
    record("BOOKING_CANCELLED");
    record("REFUND_COMPLETED");
    bookingIs("CANCELLED_BY_CUSTOMER");

    notices.publish();

    assertThat(sentKinds()).containsExactly("BOOKING_CANCELLED", "REFUND_COMPLETED");
  }

  @Test
  void aConfirmationWaitsWhileACancellationIsUndecided() {
    record("BOOKING_CONFIRMED");
    bookingIs("CANCELLATION_REQUESTED");
    notices.publish();
    assertThat(sent).isEmpty();

    bookingIs("CONFIRMED");
    notices.publish();

    assertThat(sentKinds()).containsExactly("BOOKING_CONFIRMED");
  }

  private void membership(String validUntil, boolean expired) {
    jdbc.update(
        """
        insert into commerce_payment(id,customer_id,purpose,status,currency,amount_minor,captured_at,valid_until,expired_at)
        values(?,?,'PREMIUM','CAPTURED','USD',10000,now(),now()+?::interval,case when ? then now() end)
        """,
        Ids.next(),
        customer,
        validUntil,
        expired);
  }

  @Test
  void anExpiryIsSentOnlyWhileTheCustomerHasNoNewMembership() {
    membership("-1 day", true);
    outbox.enqueue("MEMBERSHIP_EXPIRED", customer, "first", "{}");
    notices.publish();
    assertThat(sentKinds()).containsExactly("MEMBERSHIP_EXPIRED");
    assertThat(sent.getFirst().key()).isEqualTo(customer.toString());
    assertThat(body(sent.getFirst()).has("bookingId")).isFalse();

    membership("1 year", false);
    outbox.enqueue("MEMBERSHIP_EXPIRED", customer, "second", "{}");
    notices.publish();

    assertThat(sent).hasSize(1);
  }

  @Test
  void otherOutboxRecordsAreLeftAlone() {
    record("BOOKING_CREATE");
    record("MEMBERSHIP_ACTIVATED");

    notices.publish();

    assertThat(sent).isEmpty();
    assertThat(
            jdbc.queryForObject(
                "select count(*) from commerce_outbox where published_at is null", Long.class))
        .isEqualTo(2);
  }

  @Test
  @SuppressWarnings("unchecked")
  void aSecondInstanceDoesNotSendAConfirmationThatACancellationOvertook() throws Exception {
    record("BOOKING_CONFIRMED");
    KafkaTemplate<String, byte[]> failing = mock(KafkaTemplate.class);
    var second = new CompletableFuture<Void>();
    var cancelled = new AtomicReference<CompletableFuture<Void>>();
    when(failing.send(any(ProducerRecord.class)))
        .thenAnswer(
            call -> {
              CompletableFuture.runAsync(notices::publish)
                  .whenComplete((done, error) -> second.complete(done));
              second.get(10, TimeUnit.SECONDS);
              cancelled.set(CompletableFuture.runAsync(() -> bookingIs("CANCELLED_BY_CUSTOMER")));
              return CompletableFuture.failedFuture(new IllegalStateException("no answer"));
            });

    new CustomerNoticeDispatcher(jdbc, tx, failing).publish();
    cancelled.get().get(10, TimeUnit.SECONDS);
    record("BOOKING_CANCELLED");
    notices.publish();

    assertThat(sentKinds()).containsExactly("BOOKING_CANCELLED");
  }

  /** True once a statement is waiting for a lock, or false when the task finished without one. */
  private boolean waitsForALock(CompletableFuture<?> task) throws InterruptedException {
    long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
    while (!task.isDone() && System.nanoTime() < end) {
      if (jdbc.queryForObject("select count(*) from pg_locks where not granted", Long.class) > 0)
        return true;
      Thread.sleep(10);
    }
    return false;
  }

  @Test
  void aCancellationIsAcceptedOnlyAfterAConfirmationThatIsAlreadyOnItsWay() throws Exception {
    record("BOOKING_CONFIRMED");
    var cancellation = new AtomicReference<CompletableFuture<Void>>();
    var waited = new AtomicBoolean();
    when(kafka.send(any(ProducerRecord.class)))
        .thenAnswer(
            call -> {
              cancellation.set(
                  CompletableFuture.runAsync(() -> bookingIs("CANCELLATION_REQUESTED")));
              waited.set(waitsForALock(cancellation.get()));
              sent.add(call.getArgument(0));
              return CompletableFuture.completedFuture(null);
            });

    notices.publish();
    cancellation.get().get(10, TimeUnit.SECONDS);
    brokerAccepts();
    bookingIs("CANCELLED_BY_CUSTOMER");
    record("BOOKING_CANCELLED");
    notices.publish();
    notices.publish();

    assertThat(waited).isTrue();
    assertThat(sentKinds()).containsExactly("BOOKING_CONFIRMED", "BOOKING_CANCELLED");
  }

  @Test
  void aConfirmationIsNotSentWhenACancellationIsAcceptedJustBeforeIt() throws Exception {
    record("BOOKING_CONFIRMED");
    var publishing = new AtomicReference<CompletableFuture<Void>>();
    tx.executeWithoutResult(
        accepting -> {
          bookingIs("CANCELLATION_REQUESTED");
          publishing.set(CompletableFuture.runAsync(notices::publish));
          try {
            waitsForALock(publishing.get());
          } catch (InterruptedException stopped) {
            throw new IllegalStateException(stopped);
          }
        });
    publishing.get().get(10, TimeUnit.SECONDS);
    assertThat(sent).isEmpty();

    bookingIs("CANCELLED_BY_CUSTOMER");
    record("BOOKING_CANCELLED");
    notices.publish();

    assertThat(sentKinds()).containsExactly("BOOKING_CANCELLED");
  }

  @Configuration
  @EnableScheduling
  static class Scheduling {}

  @Test
  @ExtendWith(OutputCaptureExtension.class)
  void aBrokerOutageIsRetriedOnItsOwnWorkerWithoutLoggingTheCustomer(CapturedOutput log) {
    record("BOOKING_CANCELLED");
    link()
        .withUserConfiguration(Scheduling.class)
        .withPropertyValues(
            "commerce.notices.enabled=true",
            "spring.kafka.bootstrap-servers=127.0.0.1:1",
            "spring.kafka.properties.security.protocol=SASL_SSL",
            "spring.kafka.properties.sasl.mechanism=SCRAM-SHA-512",
            "spring.kafka.properties.sasl.jaas.config=org.apache.kafka.common.security.scram.ScramLoginModule required username=\"a\" password=\"b\";")
        .run(
            context -> {
              assertThat(context).hasNotFailed();
              long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
              while (!log.getAll().contains("The notice stays queued") && System.nanoTime() < end)
                Thread.sleep(50);
            });

    assertThat(log.getAll().lines().filter(line -> line.contains("The notice stays queued")))
        .isNotEmpty()
        .allSatisfy(line -> assertThat(line).contains("stomer-notice-"));
    assertThat(log.getAll()).doesNotContain(customer.toString());
  }

  private ApplicationContextRunner link() {
    return new ApplicationContextRunner()
        .withPropertyValues("spring.profiles.active=commerce")
        .withConfiguration(AutoConfigurations.of(KafkaAutoConfiguration.class))
        .withUserConfiguration(CustomerNoticeConfiguration.class)
        .withBean(JdbcTemplate.class, () -> jdbc)
        .withBean(TransactionTemplate.class, () -> tx);
  }

  @Test
  void theLinkIsOffByDefaultAndNeedsASecureBroker() {
    var app = link();
    app.run(context -> assertThat(context).doesNotHaveBean(CustomerNoticeDispatcher.class));
    var on = app.withPropertyValues("commerce.notices.enabled=true");
    on.run(context -> assertThat(context).hasFailed());
    on.withPropertyValues("spring.kafka.properties.security.protocol=SASL_SSL")
        .run(context -> assertThat(context).hasSingleBean(CustomerNoticeDispatcher.class));
  }
}
