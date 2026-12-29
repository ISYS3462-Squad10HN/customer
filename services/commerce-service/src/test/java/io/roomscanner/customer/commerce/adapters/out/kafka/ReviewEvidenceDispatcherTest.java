package io.roomscanner.customer.commerce.adapters.out.kafka;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.roomscanner.customer.commerce.CommerceDatabaseTest;
import io.roomscanner.customer.commerce.Ids;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.kafka.autoconfigure.KafkaAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

class ReviewEvidenceDispatcherTest extends CommerceDatabaseTest {
  private final UUID customer = Ids.next();
  private final UUID provider = Ids.next();
  private final UUID booking = Ids.next();
  private final List<ProducerRecord<String, byte[]>> sent = new ArrayList<>();

  @SuppressWarnings("unchecked")
  private final KafkaTemplate<String, byte[]> kafka = mock(KafkaTemplate.class);

  private final ReviewEvidenceDispatcher evidence = new ReviewEvidenceDispatcher(jdbc, tx, kafka);

  @BeforeEach
  void aBookingTheHotelHasNotAnswered() {
    brokerAccepts();
    UUID intent = Ids.next(), quote = Ids.next(), room = Ids.next();
    jdbc.update(
        "insert into commerce_intent(id,customer_id,current_handle) values(?,?,?)",
        intent,
        customer,
        quote);
    jdbc.update(
        """
        insert into commerce_quote(id,intent_id,customer_id,provider_id,room_id,city_code,check_in,check_out,room_quantity,adults,children,
          owner_quote_id,room_name,premium,repriced,currency,amount_minor,discount_amount_minor,expires_at)
        values(?,?,?,?,?,'JP-TYO','2027-01-12','2027-01-14',1,2,0,'owner-1','room',false,false,'USD',11475,0,now())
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
        values(?,?,?,?,?,?,'JP-TYO','2027-01-12','2027-01-14',1,2,0,'room','USD',11475,0,'RECONCILING_DISPATCH')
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

  private void hotelAnswered(long revision, String status, String beforeCancel) {
    jdbc.update(
        "update commerce_booking set revision=?,status=?,before_cancel=? where id=?",
        revision,
        status,
        beforeCancel,
        booking);
  }

  private List<String> sentStates() {
    return sent.stream()
        .map(message -> new JsonMapper().readTree(message.value()))
        .map(
            body ->
                body.get("appliedRevision").longValue()
                    + " "
                    + body.get("reservationStatus").stringValue())
        .toList();
  }

  @Test
  void aConfirmedStayReachesReviewsOnceWithItsFirstDayAndZone() {
    hotelAnswered(2, "CONFIRMED", null);

    evidence.publish();
    evidence.publish();

    assertThat(sent).hasSize(1);
    assertThat(sent.getFirst().topic()).isEqualTo("roomscanner.cp.commerce.booking");
    assertThat(sent.getFirst().key()).isEqualTo(booking.toString());
    assertThat(new JsonMapper().readTree(sent.getFirst().value()))
        .isEqualTo(
            new JsonMapper()
                .readTree(
                    """
                    {"version":1,"orderId":"%s","customerId":"%s","providerId":"%s","appliedRevision":2,
                     "reservationStatus":"CONFIRMED","eligibleFrom":"2027-01-12","propertyTimeZone":"Asia/Tokyo"}
                    """
                        .formatted(booking, customer, provider)));
  }

  @Test
  void nothingIsSentBeforeTheHotelAnswers() {
    evidence.publish();
    jdbc.update("update commerce_booking set status='REJECTED' where id=?", booking);
    evidence.publish();

    assertThat(sent).isEmpty();
  }

  @Test
  void aCancellationIsSentOnlyOnceItIsDecided() {
    hotelAnswered(1, "PENDING_APPROVAL", null);
    evidence.publish();
    hotelAnswered(1, "CANCELLATION_REQUESTED", "PENDING_APPROVAL");
    evidence.publish();
    hotelAnswered(2, "CANCELLATION_REQUESTED", "CONFIRMED");
    evidence.publish();
    hotelAnswered(3, "CANCELLED_BY_CUSTOMER", null);
    evidence.publish();

    assertThat(sentStates())
        .containsExactly("1 PENDING_APPROVAL", "2 CONFIRMED", "3 CANCELLED_BY_CUSTOMER");
  }

  @Test
  void anOutageKeepsTheBookingQueuedAndThenSendsItsNewestState() {
    hotelAnswered(2, "CONFIRMED", null);
    when(kafka.send(any(ProducerRecord.class)))
        .thenReturn(CompletableFuture.failedFuture(new IllegalStateException("broker down")));
    evidence.publish();
    hotelAnswered(3, "CANCELLED_BY_PROVIDER", null);
    brokerAccepts();

    evidence.publish();

    assertThat(sentStates()).containsExactly("3 CANCELLED_BY_PROVIDER");
  }

  @Test
  void aBookingThatAnotherInstanceIsSendingIsSkipped() {
    hotelAnswered(2, "CONFIRMED", null);

    tx.executeWithoutResult(
        ignored -> {
          jdbc.queryForList("select id from commerce_booking where id=? for update", booking);
          CompletableFuture.runAsync(evidence::publish).orTimeout(10, TimeUnit.SECONDS).join();
        });

    assertThat(sent).isEmpty();
    evidence.publish();
    assertThat(sentStates()).containsExactly("2 CONFIRMED");
  }

  @Test
  void theBookingStaysLockedWhileItIsSent() {
    hotelAnswered(2, "CONFIRMED", null);
    var free = new AtomicBoolean(true);
    when(kafka.send(any(ProducerRecord.class)))
        .thenAnswer(
            call ->
                CompletableFuture.runAsync(
                        () ->
                            free.set(
                                !jdbc.queryForList(
                                        "select id from commerce_booking where id=? for update skip locked",
                                        booking)
                                    .isEmpty()))
                    .orTimeout(10, TimeUnit.SECONDS));

    evidence.publish();

    assertThat(free).isFalse();
  }

  @Test
  void aMarketWithoutAKnownZoneIsSentWithoutOne() {
    jdbc.update("update commerce_booking set city_code='XX-ABC' where id=?", booking);
    hotelAnswered(2, "CONFIRMED", null);

    evidence.publish();

    assertThat(new JsonMapper().readTree(sent.getFirst().value()).has("propertyTimeZone"))
        .isFalse();
  }

  @Test
  void theLinkIsOffByDefaultAndNeedsASecureBroker() {
    var app =
        new ApplicationContextRunner()
            .withPropertyValues("spring.profiles.active=commerce")
            .withConfiguration(AutoConfigurations.of(KafkaAutoConfiguration.class))
            .withUserConfiguration(ReviewEvidenceConfiguration.class)
            .withBean(JdbcTemplate.class, () -> jdbc)
            .withBean(TransactionTemplate.class, () -> tx);
    app.run(context -> assertThat(context).doesNotHaveBean(ReviewEvidenceDispatcher.class));
    var on = app.withPropertyValues("commerce.review-evidence.enabled=true");
    on.run(context -> assertThat(context).hasFailed());
    on.withPropertyValues("spring.kafka.properties.security.protocol=SASL_SSL")
        .run(
            context ->
                assertThat(context)
                    .hasSingleBean(ReviewEvidenceDispatcher.class)
                    .hasBean("taskScheduler"));
  }
}
