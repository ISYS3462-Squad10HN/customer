package io.roomscanner.customer.commerce.adapters.out.kafka;

import static io.roomscanner.customer.commerce.adapters.out.kafka.SecuredBroker.client;
import static io.roomscanner.customer.commerce.adapters.out.kafka.SecuredBroker.env;
import static io.roomscanner.customer.commerce.adapters.out.kafka.SecuredBroker.with;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.roomscanner.customer.commerce.CommerceDatabaseTest;
import io.roomscanner.customer.commerce.Ids;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.kafka.autoconfigure.KafkaAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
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
    addBooking(booking);
  }

  private void addBooking(UUID booking) {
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
           room_quantity,adults,children,room_name,currency,amount_minor,discount_amount_minor,status,review_eligible_from)
        values(?,?,?,?,?,?,'JP-TYO','2027-01-12','2027-01-14',1,2,0,'room','USD',11475,0,'RECONCILING_DISPATCH','2027-01-12')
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
    hotelAnswered(booking, revision, status, beforeCancel);
  }

  private void hotelAnswered(UUID booking, long revision, String status, String beforeCancel) {
    jdbc.update(
        "update commerce_booking set revision=?,status=?,before_cancel=? where id=?",
        revision,
        status,
        beforeCancel,
        booking);
  }

  private List<String> sentStates() {
    return sent.stream().map(message -> state(message.value())).toList();
  }

  private static String state(byte[] message) {
    var body = new JsonMapper().readTree(message);
    return body.get("appliedRevision").longValue()
        + " "
        + body.get("reservationStatus").stringValue();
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

  @ParameterizedTest
  @NullSource
  @ValueSource(strings = {"2027-01-11", "2027-01-13"})
  void aStayWithoutTheHotelsOwnFirstDayIsSentWithoutADate(LocalDate fromHotel) {
    jdbc.update(
        "update commerce_booking set review_eligible_from=?,review_start_revision=2 where id=?",
        fromHotel,
        booking);
    hotelAnswered(2, "CONFIRMED", null);

    evidence.publish();

    assertThat(sentStates()).containsExactly("2 CONFIRMED");
    assertThat(new JsonMapper().readTree(sent.getFirst().value()).has("eligibleFrom")).isFalse();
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

  /** What a new consumer knows once compaction has kept only the last message of each booking. */
  private static Map<String, String> rebuiltFrom(List<ProducerRecord<String, byte[]>> topic) {
    var known = new HashMap<String, String>();
    topic.forEach(message -> known.put(message.key(), state(message.value())));
    return known;
  }

  private void resendEverything() {
    new ResourceDatabasePopulator(new ClassPathResource("db/operations/resend-review-evidence.sql"))
        .execute(jdbc.getDataSource());
  }

  @Test
  void aNewConsumerGetsEveryCurrentStateAfterAResendEvenIfAnInterruptedSendLandedLate() {
    UUID confirmed = Ids.next(), undecided = Ids.next();
    addBooking(confirmed);
    addBooking(undecided);
    hotelAnswered(2, "CONFIRMED", null);
    hotelAnswered(confirmed, 1, "PENDING_APPROVAL", null);
    hotelAnswered(undecided, 1, "CONFIRMED", null);
    evidence.publish();
    var interrupted = List.copyOf(sent);
    hotelAnswered(3, "CANCELLED_BY_CUSTOMER", null);
    hotelAnswered(confirmed, 2, "CONFIRMED", null);
    hotelAnswered(undecided, 1, "CANCELLATION_REQUESTED", "CONFIRMED");
    evidence.publish();
    sent.addAll(interrupted);
    evidence.publish();
    assertThat(rebuiltFrom(sent))
        .containsEntry(booking.toString(), "2 CONFIRMED")
        .containsEntry(confirmed.toString(), "1 PENDING_APPROVAL");

    resendEverything();
    evidence.publish();

    assertThat(rebuiltFrom(sent))
        .isEqualTo(
            Map.of(
                booking.toString(), "3 CANCELLED_BY_CUSTOMER",
                confirmed.toString(), "2 CONFIRMED",
                undecided.toString(), "1 CONFIRMED"));
  }

  @Test
  @EnabledIfEnvironmentVariable(named = "RUN_EVIDENCE_KAFKA", matches = "true")
  void aNewConsumerIsRebuiltCorrectlyFromARealBroker() throws Exception {
    var producer =
        new DefaultKafkaProducerFactory<>(
            client("SCRAM-SHA-512", "commerce", env("COMMERCE_PASSWORD")),
            new StringSerializer(),
            new ByteArraySerializer());
    try {
      var broker = new KafkaTemplate<>(producer);
      var live = new ReviewEvidenceDispatcher(jdbc, tx, broker);
      hotelAnswered(2, "CONFIRMED", null);
      evidence.publish();
      var first = sent.getFirst();
      broker.send(first).get(10, TimeUnit.SECONDS);
      hotelAnswered(3, "CANCELLED_BY_CUSTOMER", null);
      live.publish();
      assertThat(newConsumerKnows()).isEqualTo("3 CANCELLED_BY_CUSTOMER");
      // The first message again, as if a crashed instance's send arrived only now.
      broker.send(first).get(10, TimeUnit.SECONDS);
      assertThat(newConsumerKnows()).isEqualTo("2 CONFIRMED");

      resendEverything();
      live.publish();

      assertThat(newConsumerKnows()).isEqualTo("3 CANCELLED_BY_CUSTOMER");
      broker
          .send(new ProducerRecord<>(ReviewEvidenceDispatcher.TOPIC, booking.toString(), null))
          .get(10, TimeUnit.SECONDS);
    } finally {
      producer.destroy();
    }
  }

  /** Reads the whole topic with Reviews' login and a consumer group that never existed before. */
  private String newConsumerKnows() {
    var settings =
        with(
            client("SCRAM-SHA-512", "review", env("REVIEW_PASSWORD")),
            Map.of("group.id", "roomscanner.cp.review.rebuild." + UUID.randomUUID()));
    try (var reader =
        new KafkaConsumer<>(settings, new StringDeserializer(), new ByteArrayDeserializer())) {
      var partitions =
          reader.partitionsFor(ReviewEvidenceDispatcher.TOPIC).stream()
              .map(part -> new TopicPartition(part.topic(), part.partition()))
              .toList();
      reader.assign(partitions);
      reader.seekToBeginning(partitions);
      var ends = reader.endOffsets(partitions);
      String known = null;
      while (ends.entrySet().stream()
          .anyMatch(end -> reader.position(end.getKey()) < end.getValue()))
        for (var message : reader.poll(Duration.ofMillis(200)))
          if (booking.toString().equals(message.key())) known = state(message.value());
      return known;
    }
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
