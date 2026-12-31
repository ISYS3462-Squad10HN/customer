package io.roomscanner.customer.commerce.adapters.out.kafka;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.roomscanner.customer.commerce.CommerceDatabaseTest;
import io.roomscanner.customer.commerce.CommerceError;
import io.roomscanner.customer.commerce.Ids;
import io.roomscanner.customer.commerce.adapters.out.CommerceRepository;
import io.roomscanner.customer.commerce.application.*;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.kafka.core.KafkaTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The paid order's whole exchange with the Provider Portal. Only the broker is a double. */
class ProviderBookingFlowTest extends CommerceDatabaseTest {
  private static final Instant NOW = Instant.parse("2026-12-16T00:00:00Z");
  private static final String CREATE = "rs.cp.pp.booking-create.request";
  private static final String STATUS = "rs.cp.pp.booking-status.request";
  private static final String CANCEL = "rs.cp.pp.booking-cancel.request";
  private static final String BOOKING_ID = "bkg-0194e08c";
  private static final String RELEASE =
      "\"paymentDecision\":{\"action\":\"RELEASE\",\"paymentActionId\":\"act-1\",\"amountMinor\":11475,\"currency\":\"USD\"}";
  private static final String REFUND =
      RELEASE.replace("RELEASE", "REFUND").replace("act-1", "act-2");
  private static final String ERROR =
      "\"error\":{\"errorCode\":\"ERR_QUOTE_EXPIRED\",\"message\":\"Quote expired\"}";

  private static final LocalDate CHECK_IN = LocalDate.of(2027, 1, 15);

  private final UUID customer = Ids.next();
  private final UUID booking = Ids.next();
  private final UUID payment = Ids.next();

  /** Differs from the booking ID, as it does when the customer pays after a declined card. */
  private final UUID order = Ids.next();

  @SuppressWarnings("unchecked")
  private final KafkaTemplate<String, byte[]> kafka = mock(KafkaTemplate.class);

  private final List<ProducerRecord<String, byte[]>> sent = new ArrayList<>();
  private final DemoPaymentProcessor processor = mock(DemoPaymentProcessor.class);
  private final CommerceRepository repository = new CommerceRepository(jdbc);
  private final JsonMapper json = new JsonMapper();
  private BookingCancellationService cancellations;
  private ProviderBookingDispatcher dispatcher;
  private ProviderBookingReplies replies;
  private BookingOutcomeService outcomes;

  @BeforeEach
  void paidOrder() {
    var clock = Clock.fixed(NOW, ZoneOffset.UTC);
    var outbox = new CommerceOutbox(jdbc);
    when(processor.account()).thenReturn("platform");
    when(processor.settle(any(), anyString(), anyString(), anyString(), eq(11475L)))
        .thenReturn(captured("settled"));
    var settlement = new SettlementService(jdbc, tx, processor, outbox, clock);
    outcomes = new BookingOutcomeService(jdbc, tx, settlement, outbox);
    cancellations = new BookingCancellationService(jdbc, tx, repository, outbox);
    dispatcher = new ProviderBookingDispatcher(jdbc, tx, new ProviderMessages(kafka));
    replies = new ProviderBookingReplies(jdbc, new OwnerDecisionService(jdbc, outcomes));
    brokerAccepts();
    insertOrder();
    new BookingPaymentService(jdbc, tx, processor, outbox, clock).confirm(payment, captured("pi"));
  }

  private static PaymentPort.Result captured(String reference) {
    return new PaymentPort.Result(
        "SUCCESS", reference, "platform", "USD", 11475, NOW.minusSeconds(1));
  }

  private void brokerAccepts() {
    when(kafka.send(any(ProducerRecord.class)))
        .thenAnswer(
            call -> {
              sent.add(call.getArgument(0));
              return CompletableFuture.completedFuture(null);
            });
  }

  private void insertOrder() {
    UUID room = Ids.next(), provider = Ids.next(), intent = Ids.next(), quote = Ids.next();
    jdbc.update(
        "insert into commerce_intent(id,customer_id,current_handle) values(?,?,?)",
        intent,
        customer,
        quote);
    jdbc.update(
        """
        insert into commerce_quote(id,order_id,intent_id,customer_id,provider_id,room_id,city_code,check_in,check_out,
          room_quantity,adults,children,owner_quote_id,room_name,premium,repriced,currency,amount_minor,
          discount_amount_minor,expires_at)
        values(?,?,?,?,?,?,'JP-TYO','2027-01-15','2027-01-18',1,2,0,'owner-1','room',false,false,'USD',11475,0,?)
        """,
        quote,
        order,
        intent,
        customer,
        provider,
        room,
        Timestamp.from(NOW.plusSeconds(60)));
    jdbc.update(
        """
        insert into commerce_booking(id,customer_id,payment_id,quote_id,provider_id,room_id,city_code,check_in,check_out,
           room_quantity,adults,children,room_name,currency,amount_minor,discount_amount_minor,status)
        values(?,?,?,?,?,?,'JP-TYO','2027-01-15','2027-01-18',1,2,0,'room','USD',11475,0,'RECONCILING_PAYMENT')
        """,
        booking,
        customer,
        payment,
        quote,
        provider,
        room);
    jdbc.update(
        """
        insert into commerce_payment(id,customer_id,booking_id,purpose,status,currency,amount_minor)
        values(?,?,?,'BOOKING','PROCESSING','USD',11475)
        """,
        payment,
        customer,
        booking);
  }

  /** Runs the dispatcher as if every deadline had passed, and returns the topics it wrote to. */
  private List<String> dispatchNext() {
    jdbc.update(
        "update commerce_outbox set provider_due_at=now() where provider_due_at is not null");
    int before = sent.size();
    dispatcher.dispatch();
    return sent.subList(before, sent.size()).stream().map(ProducerRecord::topic).toList();
  }

  private static String header(ProducerRecord<String, byte[]> message, String name) {
    return new String(message.headers().lastHeader(name).value(), UTF_8);
  }

  private void reply(String topic, String fields) {
    replies.receive(message(topic, header(sent.getLast(), "correlationId"), fields));
  }

  private void outcome(String fields) {
    replies.receive(
        message(
            ProviderMessages.OUTCOME,
            null,
            "\"originSquadId\":\"SQUAD-10\",\"decidedAt\":\"2026-12-16T00:00:00Z\"," + fields));
  }

  private ConsumerRecord<String, byte[]> message(String topic, String correlation, String fields) {
    var body = "{\"orderId\":\"" + order + "\"," + fields + "}";
    var record =
        new ConsumerRecord<String, byte[]>(topic, 0, 0, order.toString(), body.getBytes(UTF_8));
    if (correlation != null) record.headers().add("correlationId", correlation.getBytes(UTF_8));
    if (topic.equals(ProviderMessages.OUTCOME)) {
      record
          .headers()
          .add("eventId", UUID.nameUUIDFromBytes(body.getBytes(UTF_8)).toString().getBytes(UTF_8));
      record.headers().add("occurredAt", NOW.toString().getBytes(UTF_8));
    }
    return record;
  }

  private void createAccepted() {
    dispatcher.dispatch();
    reply(
        ProviderMessages.CREATE_REPLY,
        "\"bookingId\":\""
            + BOOKING_ID
            + "\",\"bookingStatus\":\"PENDING_APPROVAL\",\"revision\":1");
  }

  private void confirmed() {
    createAccepted();
    outcome(
        "\"bookingId\":\""
            + BOOKING_ID
            + "\",\"bookingStatus\":\"CONFIRMED\",\"revision\":2,"
            + RELEASE);
  }

  private String status() {
    return repository.find(customer, booking).status();
  }

  private JsonNode lastBody() {
    return json.readTree(sent.getLast().value());
  }

  private void neverRefunded() {
    verify(processor, never()).settle(any(), eq("REFUND"), anyString(), anyString(), eq(11475L));
  }

  @Test
  void aPaidOrderIsSentOnceWithTheAgreedEnvelopeAndBody() {
    dispatcher.dispatch();
    dispatcher.dispatch();

    assertThat(sent).hasSize(1);
    var message = sent.getFirst();
    assertThat(message.topic()).isEqualTo(CREATE);
    assertThat(message.key()).isEqualTo(order.toString());
    assertThat(header(message, "replyTo")).isEqualTo("rs.pp.cp.booking-create.reply");
    assertThat(header(message, "idempotencyKey")).hasSizeBetween(16, 128);
    var body = lastBody();
    assertThat(body.get("originSquadId").asString()).isEqualTo("SQUAD-10");
    assertThat(body.get("orderId").asString()).isEqualTo(order.toString());
    assertThat(body.get("quoteId").asString()).isEqualTo("owner-1");
    assertThat(body.get("payment").get("status").asString()).isEqualTo("CAPTURED");
    assertThat(body.get("payment").get("amountMinor").asLong()).isEqualTo(11475);
  }

  @Test
  void approvalReleasesThePaymentAndReportsTheProvidersOwnIds() {
    confirmed();
    assertThat(status()).isEqualTo("CONFIRMED");
    verify(processor).settle(any(), eq("RELEASE"), eq("pi"), eq("USD"), eq(11475L));

    assertThat(dispatchNext()).isNotEmpty().containsOnly("rs.cp.pp.payment-settlement");
    var body = lastBody();
    assertThat(body.get("orderId").asString()).isEqualTo(order.toString());
    assertThat(body.get("bookingId").asString()).isEqualTo(BOOKING_ID);
    assertThat(body.get("paymentActionId").asString()).isEqualTo("act-1");
    assertThat(body.get("releaseResult").get("status").asString()).isEqualTo("SUCCEEDED");
    assertThat(UUID.fromString(header(sent.getLast(), "eventId"))).isNotNull();
    assertThat(dispatchNext()).isEmpty();
  }

  private void createAcceptedWith(String reviewDate) {
    dispatcher.dispatch();
    reply(
        ProviderMessages.CREATE_REPLY,
        "\"bookingId\":\""
            + BOOKING_ID
            + "\",\"bookingStatus\":\"PENDING_APPROVAL\",\"revision\":1,\"reviewEligibleFrom\":"
            + reviewDate);
  }

  private void confirmedWith(String reviewDate) {
    outcome(
        "\"bookingId\":\""
            + BOOKING_ID
            + "\",\"bookingStatus\":\"CONFIRMED\",\"revision\":2,\"reviewEligibleFrom\":"
            + reviewDate
            + ","
            + RELEASE);
  }

  private LocalDate firstReviewDate() {
    return repository.find(customer, booking).reviewEligibleFrom();
  }

  @Test
  void theFirstReviewDateComesFromTheHotel() {
    createAccepted();
    confirmedWith("\"" + CHECK_IN + "\"");

    assertThat(firstReviewDate()).isEqualTo(CHECK_IN);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "null",
        "\"2020-01-01\"",
        "\"soon\"",
        "20270115",
        "true",
        "{}",
        "[\"x\"]",
        "\"+999999999-01-01\"",
        "\"-999999999-01-01\"",
        "\"0000-01-01\"",
        "\"9999-12-31\""
      })
  void aConfirmationWithoutTheRightReviewDateIsAcceptedButNotReviewable(String reviewDate) {
    createAcceptedWith("\"" + CHECK_IN + "\"");
    confirmedWith(reviewDate);

    assertThat(status()).isEqualTo("CONFIRMED");
    assertThat(firstReviewDate()).isNull();
  }

  @Test
  void aConfirmationThatLeavesTheReviewDateOutIsNotReviewable() {
    createAcceptedWith("\"" + CHECK_IN + "\"");
    outcome(
        "\"bookingId\":\""
            + BOOKING_ID
            + "\",\"bookingStatus\":\"CONFIRMED\",\"revision\":2,"
            + RELEASE);

    assertThat(status()).isEqualTo("CONFIRMED");
    assertThat(firstReviewDate()).isNull();
  }

  @Test
  void aStatusReplyKeepsTheReviewDateTheHotelAlreadySent() {
    createAcceptedWith("\"" + CHECK_IN + "\"");
    confirmedByStatusReply();

    assertThat(firstReviewDate()).isEqualTo(CHECK_IN);
  }

  /** The hotel's status reply arrives before its own confirmation of the same revision. */
  private void confirmedByStatusReply() {
    new OwnerDecisionService(jdbc, outcomes)
        .apply(
            order,
            new OwnerDecisionService.Decision(
                2,
                "CONFIRMED",
                BOOKING_ID,
                new OwnerDecisionService.PaymentAction("act-1", 11475, "USD"),
                null));
  }

  /** What Reviews has been told about this booking so far. Pending states never allow a review. */
  private List<JsonNode> toldReviews() {
    int before = sent.size();
    new ReviewEvidenceDispatcher(jdbc, tx, kafka).publish();
    var told = sent.subList(before, sent.size());
    var bodies = told.stream().map(message -> json.readTree(message.value())).toList();
    told.clear();
    return bodies;
  }

  private void paidTheHotelOnce() {
    verify(processor).settle(any(), eq("RELEASE"), anyString(), anyString(), eq(11475L));
    neverRefunded();
  }

  @Test
  void aConfirmationAfterTheStatusReplyStillBringsItsReviewDate() {
    createAccepted();
    confirmedByStatusReply();
    assertThat(toldReviews()).isEmpty();

    confirmedWith("\"" + CHECK_IN + "\"");

    assertThat(firstReviewDate()).isEqualTo(CHECK_IN);
    var told = toldReviews();
    assertThat(told).hasSize(1);
    assertThat(told.getFirst().get("appliedRevision").asLong()).isEqualTo(2);
    assertThat(told.getFirst().get("eligibleFrom").asString()).isEqualTo(CHECK_IN.toString());
    paidTheHotelOnce();
  }

  @Test
  void anEarlierWrongDateCannotBlockTheNewerAuthoritativeConfirmation() {
    createAcceptedWith("\"2020-01-01\"");
    confirmedByStatusReply();
    assertThat(status()).isEqualTo("CONFIRMED");
    assertThat(toldReviews()).isEmpty();

    confirmedWith("\"" + CHECK_IN + "\"");

    assertThat(firstReviewDate()).isEqualTo(CHECK_IN);
    var told = toldReviews();
    assertThat(told).hasSize(1);
    assertThat(told.getFirst().get("appliedRevision").asLong()).isEqualTo(2);
    assertThat(told.getFirst().get("eligibleFrom").asString()).isEqualTo(CHECK_IN.toString());
    paidTheHotelOnce();
  }

  @ParameterizedTest
  @ValueSource(strings = {"null", "\"2020-01-01\"", "\"soon\"", "7"})
  void aLateConfirmationWithoutTheRightDateTellsReviewsThatThereIsNone(String reviewDate) {
    createAccepted();
    confirmedByStatusReply();

    confirmedWith(reviewDate);

    var told = toldReviews();
    assertThat(told).hasSize(1);
    assertThat(told.getFirst().has("eligibleFrom")).isFalse();
    paidTheHotelOnce();
  }

  @Test
  void aLateConfirmationThatContradictsTheKnownDateBlocksReviews() {
    createAcceptedWith("\"" + CHECK_IN + "\"");
    confirmedByStatusReply();
    assertThat(toldReviews().getFirst().get("eligibleFrom").asString())
        .isEqualTo(CHECK_IN.toString());

    confirmedWith("\"2020-01-01\"");

    // Reviews blocks a stay when the same revision arrives with different content.
    var told = toldReviews();
    assertThat(told).hasSize(1);
    assertThat(told.getFirst().get("appliedRevision").asLong()).isEqualTo(2);
    assertThat(told.getFirst().has("eligibleFrom")).isFalse();
    assertThat(firstReviewDate()).isNull();
    paidTheHotelOnce();
  }

  @Test
  void twoConfirmationsThatDisagreeStayBlockedUntilANewRevision() {
    createAccepted();
    confirmedWith("\"" + CHECK_IN + "\"");
    assertThat(toldReviews()).hasSize(1);
    confirmedWith("null");
    assertThat(toldReviews()).hasSize(1);

    replies.receive(confirmationAgain("\"" + CHECK_IN + "\""));

    assertThat(firstReviewDate()).isNull();
    assertThat(toldReviews()).isEmpty();
    paidTheHotelOnce();
  }

  @Test
  void theSameDateAgainTellsReviewsNothingNew() {
    createAcceptedWith("\"" + CHECK_IN + "\"");
    confirmedByStatusReply();
    assertThat(toldReviews()).hasSize(1);

    confirmedWith("\"" + CHECK_IN + "\"");

    assertThat(firstReviewDate()).isEqualTo(CHECK_IN);
    assertThat(toldReviews()).isEmpty();
    paidTheHotelOnce();
  }

  @Test
  void aLateDateIsKeptWhileACancellationIsBeingDecided() {
    createAccepted();
    confirmedByStatusReply();
    cancellations.request(customer, booking, "cancel-key-000001", null);

    confirmedWith("\"" + CHECK_IN + "\"");

    assertThat(status()).isEqualTo("CANCELLATION_REQUESTED");
    assertThat(toldReviews().getFirst().get("eligibleFrom").asString())
        .isEqualTo(CHECK_IN.toString());
    paidTheHotelOnce();
  }

  @Test
  void aDateForAnotherBookingOrAnOlderRevisionIsIgnored() {
    createAccepted();
    confirmedByStatusReply();
    String late =
        "\"bookingId\":\"%s\",\"bookingStatus\":\"CONFIRMED\",\"revision\":%d,\"reviewEligibleFrom\":\""
            + CHECK_IN
            + "\","
            + RELEASE;

    outcome(late.formatted("another-booking", 2));
    outcome(late.formatted(BOOKING_ID, 1));

    assertThat(firstReviewDate()).isNull();
    assertThat(toldReviews()).isEmpty();
    paidTheHotelOnce();
  }

  /** The same confirmation as a new event, so it is not dropped as a repeat. */
  private ConsumerRecord<String, byte[]> confirmationAgain(String reviewDate) {
    return message(
        ProviderMessages.OUTCOME,
        null,
        "\"originSquadId\":\"SQUAD-10\",\"decidedAt\":\"2026-12-17T00:00:00Z\",\"bookingId\":\""
            + BOOKING_ID
            + "\",\"bookingStatus\":\"CONFIRMED\",\"revision\":2,\"reviewEligibleFrom\":"
            + reviewDate
            + ","
            + RELEASE);
  }

  @Test
  void aProviderIdTheBrowserContractCannotCarryIsLeftOut() {
    createAccepted();
    assertThat(repository.find(customer, booking).providerBookingId()).isNull();
  }

  @Test
  void aPlainUuidFromTheProviderReachesTheBrowserUnchanged() {
    var id = Ids.next();
    dispatcher.dispatch();
    reply(
        ProviderMessages.CREATE_REPLY,
        "\"bookingId\":\"" + id + "\",\"bookingStatus\":\"PENDING_APPROVAL\",\"revision\":1");
    assertThat(repository.find(customer, booking).providerBookingId()).isEqualTo(id);
  }

  @Test
  void repeatedAndOlderMessagesChangeNothing() {
    confirmed();
    String confirmed =
        "\"bookingId\":\""
            + BOOKING_ID
            + "\",\"bookingStatus\":\"CONFIRMED\",\"revision\":2,"
            + RELEASE;
    outcome(confirmed);
    outcome(confirmed.replace("\"revision\":2", "\"revision\":1"));
    replies.receive(
        message(
            ProviderMessages.CREATE_REPLY,
            header(sent.getFirst(), "correlationId"),
            "\"bookingId\":null,\"bookingStatus\":\"REJECTED\",\"revision\":9," + REFUND));

    assertThat(status()).isEqualTo("CONFIRMED");
    verify(processor).settle(any(), eq("RELEASE"), anyString(), anyString(), eq(11475L));
    neverRefunded();
  }

  @Test
  void aReusedOutcomeEventIdNeverChangesTheCommittedDecision() {
    createAccepted();
    String fields =
        "\"originSquadId\":\"SQUAD-10\",\"decidedAt\":\"2026-12-16T00:00:00Z\",\"bookingId\":\""
            + BOOKING_ID
            + "\",\"bookingStatus\":\"CONFIRMED\",\"revision\":2,"
            + RELEASE;
    var accepted = message(ProviderMessages.OUTCOME, null, fields);
    replies.receive(accepted);
    var contradictory =
        message(
            ProviderMessages.OUTCOME,
            null,
            fields
                .replace("CONFIRMED", "CANCELLED_BY_PROVIDER")
                .replace("\"revision\":2", "\"revision\":3")
                .replace(RELEASE, REFUND));
    contradictory
        .headers()
        .remove("eventId")
        .add("eventId", accepted.headers().lastHeader("eventId").value());
    replies.receive(contradictory);
    assertThat(status()).isEqualTo("CONFIRMED");
    assertThat(
            jdbc.queryForObject(
                "select count(*) from commerce_inbox where source='provider-outcome'", Long.class))
        .isEqualTo(1);
    neverRefunded();
  }

  @Test
  void anOutcomeMissingItsStableEventHeaderNeverSettles() {
    createAccepted();
    var invalid =
        message(
            ProviderMessages.OUTCOME,
            null,
            "\"originSquadId\":\"SQUAD-10\",\"decidedAt\":\"2026-12-16T00:00:00Z\",\"bookingId\":\""
                + BOOKING_ID
                + "\",\"bookingStatus\":\"CONFIRMED\",\"revision\":2,"
                + RELEASE);
    invalid.headers().remove("eventId");
    assertThatThrownBy(() -> replies.receive(invalid)).isInstanceOf(IllegalArgumentException.class);
    assertThat(status()).isEqualTo("PENDING_APPROVAL");
    verify(processor, never()).settle(any(), anyString(), anyString(), anyString(), eq(11475L));
  }

  @Test
  void anImmediateRejectionRefundsTheCustomer() {
    dispatcher.dispatch();
    reply(
        ProviderMessages.CREATE_REPLY,
        "\"bookingId\":null,\"bookingStatus\":\"REJECTED\",\"revision\":1," + REFUND + "," + ERROR);
    assertThat(status()).isEqualTo("REJECTED");
    verify(processor).settle(any(), eq("REFUND"), eq("pi"), eq("USD"), eq(11475L));
  }

  @Test
  void theReceptionistCanRejectAPendingBookingWithoutNamingIt() {
    createAccepted();
    outcome("\"bookingId\":null,\"bookingStatus\":\"REJECTED\",\"revision\":2," + REFUND);
    assertThat(status()).isEqualTo("REJECTED");
  }

  @Test
  void aSilentCreateChecksStatusBeforeEachOfThreeResendsThenOnlyChecks() {
    var topics = new ArrayList<String>();
    for (int step = 0; step < 9; step++) topics.addAll(dispatchNext());

    assertThat(topics)
        .containsExactly(CREATE, STATUS, CREATE, STATUS, CREATE, STATUS, CREATE, STATUS, STATUS);
    var creates = sent.stream().filter(message -> message.topic().equals(CREATE)).toList();
    assertThat(creates)
        .allSatisfy(
            message -> {
              assertThat(message.value()).isEqualTo(creates.getFirst().value());
              assertThat(header(message, "correlationId"))
                  .isEqualTo(header(creates.getFirst(), "correlationId"));
              assertThat(header(message, "sentAt")).isEqualTo(header(creates.getFirst(), "sentAt"));
            });
    assertThat(lastBody().propertyNames()).containsExactlyInAnyOrder("originSquadId", "orderId");
    assertThat(status()).isEqualTo("RECONCILING_DISPATCH");
    neverRefunded();
  }

  @Test
  void theFirstLateCheckWaitsUntilFiveMinutesAfterTheQuoteExpires() {
    var expiry = Instant.now().plusSeconds(600);
    jdbc.update("update commerce_quote set expires_at=?", Timestamp.from(expiry));
    for (int step = 0; step < 7; step++) dispatchNext();

    var due =
        jdbc.queryForObject(
            "select provider_due_at from commerce_outbox where kind='BOOKING_CREATE'",
            Timestamp.class);
    assertThat(due.toInstant()).isBetween(expiry.plusSeconds(299), expiry.plusSeconds(301));
  }

  @Test
  void repeatedUnknownAfterTheCapOnlyReconcilesEvenAfterRestart() {
    for (int step = 0; step < 8; step++) dispatchNext();
    for (int step = 0; step < 6; step++) {
      assertThat(sent.getLast().topic()).isEqualTo(STATUS);
      reply(ProviderMessages.STATUS_REPLY, "\"result\":\"UNKNOWN\"");
      reply(ProviderMessages.STATUS_REPLY, "\"result\":\"UNKNOWN\"");
      dispatcher = new ProviderBookingDispatcher(jdbc, tx, new ProviderMessages(kafka));
      assertThat(dispatchNext()).containsExactly(STATUS);
    }
    assertThat(sent.stream().filter(message -> message.topic().equals(CREATE))).hasSize(4);
    assertThat(status()).isEqualTo("RECONCILING_DISPATCH");
    neverRefunded();
  }

  @Test
  void aStatusCheckRecoversALostReplyWithoutResending() {
    dispatchNext();
    dispatchNext();
    reply(
        ProviderMessages.STATUS_REPLY,
        "\"result\":\"FOUND\",\"revision\":1,\"reservation\":{\"bookingId\":\""
            + BOOKING_ID
            + "\",\"bookingStatus\":\"PENDING_APPROVAL\"}");
    assertThat(status()).isEqualTo("PENDING_APPROVAL");
    assertThat(dispatchNext()).isEmpty();
  }

  @Test
  void aStatusCheckRecoversALostRejection() {
    dispatchNext();
    dispatchNext();
    reply(
        ProviderMessages.STATUS_REPLY,
        "\"result\":\"TERMINAL_REJECTION\",\"revision\":1,\"rejectionCode\":\"ERR_QUOTE_EXPIRED\","
            + REFUND);
    assertThat(status()).isEqualTo("REJECTED");
  }

  @Test
  void aBrokerOutageKeepsTheOrderQueued() {
    when(kafka.send(any(ProducerRecord.class)))
        .thenReturn(CompletableFuture.failedFuture(new IllegalStateException("broker down")));
    dispatcher.dispatch();
    assertThat(sent).isEmpty();

    brokerAccepts();
    assertThat(dispatchNext()).containsExactly(STATUS);
    assertThat(dispatchNext()).containsExactly(CREATE);
  }

  @Test
  void aLostAcknowledgementStillConsumesTheSendAndRestartKeepsTheLimit() {
    var possiblyDelivered = new ArrayList<ProducerRecord<String, byte[]>>();
    when(kafka.send(any(ProducerRecord.class)))
        .thenAnswer(
            call -> {
              possiblyDelivered.add(call.getArgument(0));
              return CompletableFuture.failedFuture(new IllegalStateException("lost ack"));
            });
    for (int step = 0; step < 12; step++) {
      dispatchNext();
      dispatcher = new ProviderBookingDispatcher(jdbc, tx, new ProviderMessages(kafka));
    }
    var creates =
        possiblyDelivered.stream().filter(message -> message.topic().equals(CREATE)).toList();
    assertThat(creates)
        .hasSize(4)
        .allSatisfy(
            message -> {
              assertThat(message.value()).isEqualTo(creates.getFirst().value());
              assertThat(message.headers()).isEqualTo(creates.getFirst().headers());
            });
    brokerAccepts();
    for (int step = 0; step < 6; step++) {
      assertThat(dispatchNext()).containsExactly(STATUS);
      reply(ProviderMessages.STATUS_REPLY, "\"result\":\"UNKNOWN\"");
    }
    assertThat(status()).isEqualTo("RECONCILING_DISPATCH");
    neverRefunded();
  }

  @Test
  void twoInstancesSendEachCommandOnce() throws Exception {
    var outbox = new CommerceOutbox(jdbc);
    for (int i = 0; i < 20; i++) {
      var id = Ids.next();
      outbox.enqueue("BOOKING_CREATE", id, id.toString(), "{\"orderId\":\"" + id + "\"}");
    }
    var orders = new java.util.concurrent.ConcurrentLinkedQueue<String>();
    when(kafka.send(any(ProducerRecord.class)))
        .thenAnswer(
            call -> {
              orders.add(call.<ProducerRecord<String, byte[]>>getArgument(0).key());
              Thread.sleep(5);
              return CompletableFuture.completedFuture(null);
            });
    var other = new ProviderBookingDispatcher(jdbc, tx, new ProviderMessages(kafka));
    var second = Thread.ofPlatform().start(other::dispatch);
    dispatcher.dispatch();
    second.join();

    assertThat(orders).hasSize(21).doesNotHaveDuplicates();
  }

  @Test
  void anUnacknowledgedSettlementIsRepeatedWithTheSameEventId() {
    confirmed();
    var failed = new ArrayList<ProducerRecord<String, byte[]>>();
    when(kafka.send(any(ProducerRecord.class)))
        .thenAnswer(
            call -> {
              failed.add(call.getArgument(0));
              return CompletableFuture.failedFuture(new IllegalStateException("lost ack"));
            });
    dispatcher.dispatch();
    brokerAccepts();
    dispatchNext();

    assertThat(sent)
        .anySatisfy(
            message -> {
              assertThat(message.topic()).isEqualTo("rs.cp.pp.payment-settlement");
              assertThat(header(message, "eventId"))
                  .isEqualTo(header(failed.getFirst(), "eventId"));
              assertThat(message.value()).isEqualTo(failed.getFirst().value());
            });
  }

  @Test
  void anAcceptedCancellationWaitsForTheOutcomeBeforeRefunding() {
    confirmed();
    cancellations.request(customer, booking, "cancel-key-000001", "Plans changed");
    assertThat(dispatchNext()).contains(CANCEL);
    var cancel =
        sent.stream().filter(message -> message.topic().equals(CANCEL)).findFirst().orElseThrow();
    assertThat(json.readTree(cancel.value()).get("bookingId").asString()).isEqualTo(BOOKING_ID);
    replies.receive(
        message(
            ProviderMessages.CANCEL_REPLY,
            header(cancel, "correlationId"),
            "\"bookingId\":\""
                + BOOKING_ID
                + "\",\"decision\":\"ACCEPTED\",\"bookingStatus\":\"CANCELLED_BY_CUSTOMER\""));
    assertThat(status()).isEqualTo("CANCELLATION_REQUESTED");
    neverRefunded();

    outcome(
        "\"bookingId\":\""
            + BOOKING_ID
            + "\",\"bookingStatus\":\"CANCELLED_BY_CUSTOMER\",\"revision\":3,"
            + REFUND);
    assertThat(status()).isEqualTo("CANCELLED_BY_CUSTOMER");
    verify(processor).settle(any(), eq("REFUND"), eq("pi"), eq("USD"), eq(11475L));
  }

  @Test
  void anAcceptedCancellationIsRefundedEvenWhenItsOutcomeIsLost() {
    createAccepted();
    cancellations.request(customer, booking, "cancel-key-000001", null);
    dispatchNext();
    reply(
        ProviderMessages.CANCEL_REPLY,
        "\"bookingId\":\""
            + BOOKING_ID
            + "\",\"decision\":\"ACCEPTED\",\"bookingStatus\":\"CANCELLED_BY_CUSTOMER\"");
    neverRefunded();

    assertThat(dispatchNext()).containsExactly(STATUS);
    reply(
        ProviderMessages.STATUS_REPLY,
        "\"result\":\"FOUND\",\"revision\":2,\"reservation\":{\"bookingId\":\""
            + BOOKING_ID
            + "\",\"bookingStatus\":\"CANCELLED_BY_CUSTOMER\"},"
            + REFUND);

    assertThat(status()).isEqualTo("CANCELLED_BY_CUSTOMER");
    verify(processor).settle(any(), eq("REFUND"), eq("pi"), eq("USD"), eq(11475L));
    assertThat(dispatchNext()).doesNotContain(STATUS, CANCEL);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "\"result\":\"UNKNOWN\"",
        "\"result\":\"FOUND\",\"revision\":1,\"reservation\":{\"bookingId\":\"bkg-0194e08c\",\"bookingStatus\":\"PENDING_APPROVAL\"}"
      })
  void anUnansweredCancellationIsResentAtMostThreeTimes(String checked) {
    createAccepted();
    cancellations.request(customer, booking, "cancel-key-000001", null);
    for (int step = 0; step < 14; step++) {
      dispatchNext();
      if (sent.getLast().topic().equals(STATUS)) reply(ProviderMessages.STATUS_REPLY, checked);
    }
    assertThat(sent.stream().filter(message -> message.topic().equals(CANCEL))).hasSize(4);
    assertThat(dispatchNext()).containsExactly(STATUS);
    assertThat(status()).isEqualTo("CANCELLATION_REQUESTED");
    neverRefunded();
  }

  @Test
  void aCancellationHeldForTheCreateNamesTheBookingOnceItIsKnown() {
    dispatcher.dispatch();
    cancellations.request(customer, booking, "cancel-key-000001", null);
    reply(
        ProviderMessages.CREATE_REPLY,
        "\"bookingId\":\""
            + BOOKING_ID
            + "\",\"bookingStatus\":\"PENDING_APPROVAL\",\"revision\":1");

    assertThat(dispatchNext()).containsExactly(CANCEL);
    assertThat(lastBody().get("bookingId").asString()).isEqualTo(BOOKING_ID);
  }

  @Test
  void aRefusedCancellationRestoresTheBooking() {
    createAccepted();
    cancellations.request(customer, booking, "cancel-key-000001", null);
    dispatchNext();
    reply(
        ProviderMessages.CANCEL_REPLY,
        "\"bookingId\":\"" + BOOKING_ID + "\",\"decision\":\"REJECTED\"");
    assertThat(status()).isEqualTo("PENDING_APPROVAL");
    assertThat(dispatchNext()).isEmpty();
  }

  @Test
  void anOldCancellationRefusalCannotUndoANewerRequestEvenIfItsReplyHandlerReplays() {
    createAccepted();
    cancellations.request(customer, booking, "cancel-key-000001", null);
    dispatchNext();
    long oldCommand =
        jdbc.queryForObject(
            "select id from commerce_outbox where kind='BOOKING_CANCEL'", Long.class);
    var service =
        new OwnerDecisionService(
            jdbc,
            new BookingOutcomeService(
                jdbc,
                tx,
                new SettlementService(
                    jdbc,
                    tx,
                    processor,
                    new CommerceOutbox(jdbc),
                    Clock.fixed(NOW, ZoneOffset.UTC)),
                new CommerceOutbox(jdbc)));
    service.cancelRefused(order, oldCommand);
    assertThat(status()).isEqualTo("PENDING_APPROVAL");
    assertThat(
            jdbc.queryForObject(
                "select count(*) from commerce_inbox where source='local' and event_id=?",
                Long.class,
                Long.toString(oldCommand)))
        .isEqualTo(1);
    cancellations.request(customer, booking, "cancel-key-000002", null);
    // A consumer that had already performed the old lookup can still reach the service.
    service.cancelRefused(order, oldCommand);
    assertThat(status()).isEqualTo("CANCELLATION_REQUESTED");
    assertThat(dispatchNext()).containsExactly(CANCEL);
    neverRefunded();
  }

  @Test
  void anUncertainCancellationStaysOpenAndIsRepeated() {
    createAccepted();
    cancellations.request(customer, booking, "cancel-key-000001", null);
    dispatchNext();
    reply(ProviderMessages.CANCEL_REPLY, "\"bookingId\":null,\"decision\":\"OUTCOME_UNKNOWN\"");
    assertThat(status()).isEqualTo("CANCELLATION_REQUESTED");
    assertThat(dispatchNext()).containsExactly(STATUS);
    reply(
        ProviderMessages.STATUS_REPLY,
        "\"result\":\"FOUND\",\"revision\":1,\"reservation\":{\"bookingId\":\""
            + BOOKING_ID
            + "\",\"bookingStatus\":\"PENDING_APPROVAL\"}");
    assertThat(dispatchNext()).containsExactly(CANCEL);
    neverRefunded();
  }

  @Test
  void aCancellationWaitsForTheCreateThenClosesAnOrderTheProviderNeverHad() {
    dispatchNext();
    cancellations.request(customer, booking, "cancel-key-000001", null);
    var topics = new ArrayList<String>();
    for (int step = 0; step < 5; step++) topics.addAll(dispatchNext());
    assertThat(topics).hasSize(5).doesNotContain(CANCEL);

    // PP may read them in either order. A cancellation read first closes the order for good.
    assertThat(dispatchNext()).containsExactly(CREATE, CANCEL);
    var cancel =
        sent.stream().filter(message -> message.topic().equals(CANCEL)).findFirst().orElseThrow();
    assertThat(json.readTree(cancel.value()).get("bookingId").isNull()).isTrue();
    replies.receive(
        message(
            ProviderMessages.CANCEL_REPLY,
            header(cancel, "correlationId"),
            "\"bookingId\":null,\"decision\":\"TERMINAL_REJECTION\",\"revision\":1,\"rejectionCode\":\"ERR_CANCELLED_BEFORE_CREATE\","
                + REFUND));
    assertThat(status()).isEqualTo("REJECTED");
    verify(processor).settle(any(), eq("REFUND"), eq("pi"), eq("USD"), eq(11475L));
  }

  @ParameterizedTest
  @ValueSource(strings = {"\"amountMinor\":11474", "\"currency\":\"KRW\""})
  void aDecisionForADifferentAmountMovesNoMoney(String wrong) {
    createAccepted();
    var field = wrong.contains("amount") ? "\"amountMinor\":11475" : "\"currency\":\"USD\"";
    assertThatThrownBy(
            () ->
                outcome(
                    "\"bookingId\":\""
                        + BOOKING_ID
                        + "\",\"bookingStatus\":\"CONFIRMED\",\"revision\":2,"
                        + RELEASE.replace(field, wrong)))
        .isInstanceOf(CommerceError.class);
    assertThat(status()).isEqualTo("PENDING_APPROVAL");
    verify(processor, never()).settle(any(), anyString(), anyString(), anyString(), eq(11475L));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "\"bookingStatus\":\"PENDING_APPROVAL\",\"bookingId\":\"b\"",
        "\"bookingStatus\":\"PENDING_APPROVAL\",\"bookingId\":\"b\",\"revision\":0",
        "\"bookingStatus\":\"CONFIRMED\",\"bookingId\":\"b\",\"revision\":1",
        "\"bookingStatus\":\"REJECTED\",\"bookingId\":null,\"revision\":1,\"paymentDecision\":{\"action\":\"RELEASE\",\"paymentActionId\":\"a\",\"amountMinor\":11475,\"currency\":\"USD\"}",
        "\"bookingStatus\":\"REJECTED\",\"bookingId\":null,\"revision\":1,\"paymentDecision\":{\"action\":\"REFUND\"}"
      })
  void aReplyOutsideTheContractIsRefusedAndTheOrderStaysOpen(String fields) {
    dispatcher.dispatch();
    assertThatThrownBy(() -> reply(ProviderMessages.CREATE_REPLY, fields))
        .isInstanceOf(IllegalArgumentException.class);
    assertThat(status()).isEqualTo("RECONCILING_DISPATCH");
    assertThat(dispatchNext()).containsExactly(STATUS);
  }

  @Test
  void wrongReplyKindCannotCompleteCreateOrCancel() {
    var create = dispatchNext();
    assertThat(create).containsExactly(CREATE);
    assertThatThrownBy(
            () ->
                reply(
                    ProviderMessages.CANCEL_REPLY,
                    "\"bookingId\":null,\"decision\":\"TERMINAL_REJECTION\",\"revision\":1,\"rejectionCode\":\"ERR_CANCELLED_BEFORE_CREATE\","
                        + REFUND))
        .isInstanceOf(IllegalArgumentException.class);
    assertThat(status()).isEqualTo("RECONCILING_DISPATCH");
    assertThat(dispatchNext()).containsExactly(STATUS);
    assertThat(dispatchNext()).containsExactly(CREATE);
    reply(
        ProviderMessages.CREATE_REPLY,
        "\"bookingId\":\""
            + BOOKING_ID
            + "\",\"bookingStatus\":\"PENDING_APPROVAL\",\"revision\":1");
    cancellations.request(customer, booking, "cancel-key-000001", null);
    assertThat(dispatchNext()).containsExactly(CANCEL);
    assertThatThrownBy(
            () ->
                reply(
                    ProviderMessages.CREATE_REPLY,
                    "\"bookingId\":null,\"bookingStatus\":\"REJECTED\",\"revision\":2,"
                        + REFUND
                        + ","
                        + ERROR))
        .isInstanceOf(IllegalArgumentException.class);
    assertThat(status()).isEqualTo("CANCELLATION_REQUESTED");
    assertThat(dispatchNext()).containsExactly(STATUS);
    neverRefunded();
  }

  @Test
  void matchingCorrelationButWrongPartitionKeyCannotRefund() {
    dispatchNext();
    var valid =
        message(
            ProviderMessages.CREATE_REPLY,
            header(sent.getLast(), "correlationId"),
            "\"bookingId\":null,\"bookingStatus\":\"REJECTED\",\"revision\":1,"
                + REFUND
                + ","
                + ERROR);
    var invalid =
        new ConsumerRecord<String, byte[]>(
            valid.topic(), 0, 0, Ids.next().toString(), valid.value());
    valid.headers().forEach(h -> invalid.headers().add(h));
    assertThatThrownBy(() -> replies.receive(invalid)).isInstanceOf(IllegalArgumentException.class);
    var otherOrder = Ids.next().toString();
    var wrongOrder =
        new ConsumerRecord<String, byte[]>(
            valid.topic(),
            0,
            0,
            otherOrder,
            new String(valid.value(), UTF_8).replace(order.toString(), otherOrder).getBytes(UTF_8));
    valid.headers().forEach(h -> wrongOrder.headers().add(h));
    assertThatThrownBy(() -> replies.receive(wrongOrder))
        .isInstanceOf(IllegalArgumentException.class);
    assertThat(status()).isEqualTo("RECONCILING_DISPATCH");
    assertThat(dispatchNext()).containsExactly(STATUS);
    neverRefunded();
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "\"bookingId\":null,\"bookingStatus\":\"REJECTED\",\"revision\":1",
        "\"bookingId\":null,\"bookingStatus\":\"REJECTED\",\"revision\":1,\"paymentDecision\":{\"action\":\"REFUND\",\"paymentActionId\":\"act-2\",\"amountMinor\":11475,\"currency\":\"USD\"}",
        "\"bookingStatus\":\"REJECTED\",\"revision\":1,\"paymentDecision\":{\"action\":\"REFUND\",\"paymentActionId\":\"act-2\",\"amountMinor\":11475,\"currency\":\"USD\"},"
            + ERROR,
        "\"bookingId\":\"other\",\"bookingStatus\":\"REJECTED\",\"revision\":1,\"paymentDecision\":{\"action\":\"REFUND\",\"paymentActionId\":\"act-2\",\"amountMinor\":11475,\"currency\":\"USD\"},"
            + ERROR
      })
  void incompleteOrContradictoryRejectionsNeverRefund(String fields) {
    dispatchNext();
    assertThatThrownBy(() -> reply(ProviderMessages.CREATE_REPLY, fields))
        .isInstanceOf(IllegalArgumentException.class);
    assertThat(status()).isEqualTo("RECONCILING_DISPATCH");
    assertThat(dispatchNext()).containsExactly(STATUS);
    neverRefunded();
  }

  @Test
  void unknownWithRefundAndTerminalWithoutCodeAreRejected() {
    dispatchNext();
    dispatchNext();
    assertThatThrownBy(
            () -> reply(ProviderMessages.STATUS_REPLY, "\"result\":\"UNKNOWN\"," + REFUND))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(
            () ->
                reply(
                    ProviderMessages.STATUS_REPLY,
                    "\"result\":\"TERMINAL_REJECTION\",\"revision\":1," + REFUND))
        .isInstanceOf(IllegalArgumentException.class);
    assertThat(status()).isEqualTo("RECONCILING_DISPATCH");
    neverRefunded();
  }

  @Test
  void cancellationRefusalForAnotherBookingCannotRestore() {
    createAccepted();
    cancellations.request(customer, booking, "cancel-key-000001", null);
    dispatchNext();
    assertThatThrownBy(
            () ->
                reply(
                    ProviderMessages.CANCEL_REPLY,
                    "\"bookingId\":\"wrong-booking\",\"decision\":\"REJECTED\""))
        .isInstanceOf(IllegalArgumentException.class);
    assertThat(status()).isEqualTo("CANCELLATION_REQUESTED");
    assertThat(dispatchNext()).containsExactly(STATUS);
    neverRefunded();
  }

  @Test
  void olderTerminalStatusCannotConsumeANewerPendingCancellation() {
    confirmed();
    cancellations.request(customer, booking, "cancel-key-000001", null);
    dispatchNext();
    assertThat(dispatchNext()).containsExactly(STATUS);
    reply(
        ProviderMessages.STATUS_REPLY,
        "\"result\":\"FOUND\",\"revision\":1,\"reservation\":{\"bookingId\":\""
            + BOOKING_ID
            + "\",\"bookingStatus\":\"CANCELLED_BY_CUSTOMER\"},"
            + REFUND);
    assertThat(status()).isEqualTo("CANCELLATION_REQUESTED");
    assertThat(dispatchNext()).containsExactly(CANCEL);
    neverRefunded();
  }

  @Test
  void anotherSquadsOutcomeIsIgnored() {
    createAccepted();
    replies.receive(
        message(
            ProviderMessages.OUTCOME,
            null,
            "\"originSquadId\":\"SQUAD-11\",\"bookingId\":null,\"bookingStatus\":\"REJECTED\",\"revision\":2,"
                + REFUND));
    assertThat(status()).isEqualTo("PENDING_APPROVAL");
  }

  @Test
  void workTheLocalRelayFinishedIsNeverSentToThePartner() {
    jdbc.update(
        "insert into commerce_inbox(source,event_id) select 'local',id::text from commerce_outbox");
    dispatcher.dispatch();
    assertThat(sent).isEmpty();
  }
}
