package io.roomscanner.customer.commerce.adapters.out.kafka;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.roomscanner.customer.commerce.CommerceDatabaseTest;
import io.roomscanner.customer.commerce.CommerceError;
import io.roomscanner.customer.commerce.Ids;
import io.roomscanner.customer.commerce.adapters.in.PartnerBookingController;
import io.roomscanner.customer.commerce.adapters.in.PartnerBookingController.Cancellation;
import io.roomscanner.customer.commerce.adapters.out.CommerceRepository;
import io.roomscanner.customer.commerce.application.PartnerBookings;
import io.roomscanner.customer.commerce.application.PartnerBookings.Guest;
import io.roomscanner.customer.commerce.application.PartnerBookings.Order;
import io.roomscanner.customer.commerce.application.PartnerBookings.QuoteRequest;
import io.roomscanner.customer.commerce.application.PartnerBookings.SeparateStay;
import io.roomscanner.customer.commerce.application.PartnerOutcomes;
import io.roomscanner.customer.commerce.domain.booking.BookingQuotePolicy.Stay;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** A stay in another squad's room, from price to refund. Only the broker is a double. */
class PmsBookingFlowTest extends CommerceDatabaseTest {
  private static final String QUOTE = "pms.booking.quote";
  private static final String CREATE = "pms.booking.create";
  private static final String CANCEL = "pms.booking.cancel";
  private static final String NO_REFUND =
      "{\"movement\":\"NONE\",\"status\":\"NOT_APPLICABLE\",\"amount\":null}";

  private final UUID customer = Ids.next();
  private final UUID room = Ids.next();
  private final UUID session = UUID.randomUUID();
  private final UUID quoteId = UUID.randomUUID();
  private final UUID reservation = UUID.randomUUID();
  private final AtomicInteger keys = new AtomicInteger();
  private final JsonMapper json = new JsonMapper();
  private final List<ProducerRecord<String, byte[]>> sent = new ArrayList<>();

  @SuppressWarnings("unchecked")
  private final KafkaTemplate<String, byte[]> kafka = mock(KafkaTemplate.class);

  private final PartnerBookings bookings =
      new PartnerBookings(jdbc, tx, new CommerceRepository(jdbc), "http://localhost:3000");
  private final PartnerBookingController web = new PartnerBookingController(bookings);
  private final PmsDispatcher dispatcher = new PmsDispatcher(jdbc, tx, kafka);
  private final PmsReplies replies =
      new PmsReplies(new PartnerOutcomes(jdbc, tx, "www.sandbox.paypal.com"));

  @BeforeEach
  void brokerAccepts() {
    when(kafka.send(any(ProducerRecord.class)))
        .thenAnswer(
            call -> {
              sent.add(call.getArgument(0));
              return CompletableFuture.completedFuture(null);
            });
  }

  private void brokerRefuses() {
    when(kafka.send(any(ProducerRecord.class)))
        .thenReturn(CompletableFuture.failedFuture(new IllegalStateException("down")));
  }

  // --- the customer's side ---

  private Stay stay() {
    return new Stay(
        Ids.next(),
        room,
        "VN-HAN",
        LocalDate.parse("2027-01-12"),
        LocalDate.parse("2027-01-15"),
        1,
        2,
        0);
  }

  private static Guest guest() {
    return new Guest("Linh Nguyen", "linh@mail.example", "+84901234567", "VN");
  }

  private String nextKey() {
    return "partner-key-%06d".formatted(keys.incrementAndGet());
  }

  private Order ask(String key, String squad, UUID replaces) {
    return web.quote(customer, key, new QuoteRequest(stay(), squad, guest(), replaces));
  }

  private UUID asked() {
    return ask(nextKey(), "SQUAD-9", null).orderId();
  }

  private UUID quoted() {
    var id = asked();
    dispatcher.dispatch();
    answerQuote(quoteReply());
    return id;
  }

  private UUID booking() {
    var id = quoted();
    web.openPayment(customer, id, null);
    web.paymentReturn(customer, id);
    dispatcher.dispatch();
    return id;
  }

  private void pauseCheckouts() {
    ReflectionTestUtils.setField(bookings, "checkoutEnabled", false);
  }

  private UUID created() {
    var id = booking();
    reply(CREATE, ok("BookingResult", createdResult(id)));
    return id;
  }

  private Order order(UUID id) {
    return web.get(customer, id);
  }

  // --- the partner's side ---

  private JsonNode body(ProducerRecord<String, byte[]> message) {
    return json.readTree(message.value());
  }

  private List<ProducerRecord<String, byte[]>> requests(String exchange) {
    return sent.stream().filter(m -> m.topic().equals(exchange + ".request")).toList();
  }

  private void receive(String topic, String body) {
    replies.receive(new ConsumerRecord<>(topic, 0, 0, "key", body.getBytes(UTF_8)));
  }

  /** Answers the newest request of an exchange. */
  private void reply(String exchange, String template) {
    reply(exchange, template, requests(exchange).getLast().key());
  }

  private void reply(String exchange, String template, String key) {
    var correlation = body(requests(exchange).getLast()).get("correlationId").asString();
    var bytes = template.replace("CORRELATION", correlation).getBytes(UTF_8);
    replies.receive(new ConsumerRecord<>(exchange + ".response", 0, 0, key, bytes));
  }

  private void answerQuote(String payload) {
    reply(QUOTE, ok("Quote", payload));
  }

  private static String envelope(String type, String rest) {
    return """
    {"messageId":"%s","correlationId":"CORRELATION","type":"%s","version":1,"source":"PMS",
     "squadCode":"SQUAD-10","sentAt":"2026-12-23T00:00:00Z",%s}"""
        .formatted(UUID.randomUUID(), type, rest);
  }

  private static String ok(String type, String payload) {
    return envelope(type, "\"status\":\"OK\",\"payload\":" + payload);
  }

  private static String error(String type, String code, boolean retryable, String details) {
    return envelope(
        type,
        """
        "status":"ERROR","payload":null,"error":{"code":"%s","message":"no","retryable":%s,"details":%s}"""
            .formatted(code, retryable, details));
  }

  private String quoteReply() {
    return """
    {"quoteId":"%s","roomId":"%s","squadCode":"SQUAD-9","checkIn":"2027-01-12","checkOut":"2027-01-15",
     "nights":3,"quantity":1,"pricePerNight":{"currency":"USD","value":"120.00"},
     "subtotal":{"currency":"USD","value":"360.00"},"discount":null,
     "total":{"currency":"USD","value":"360.00"},"expiresAt":"%s","payment":{"mode":"OWNER_COLLECTED"},
     "paymentUrl":"https://www.sandbox.paypal.com/checkoutnow?token=1","paymentSessionId":"%s",
     "cancellationPolicy":"Free cancellation before check-in."}"""
        .formatted(quoteId, room, Instant.now().plusSeconds(900), session);
  }

  private String stayRecord(UUID id, String status) {
    return """
    {"bookingId":"%s","orderId":"%s","status":"%s","roomId":"%s","squadCode":"SQUAD-9",
     "total":{"currency":"USD","value":"360.00"},"funds":%s}"""
        .formatted(reservation, id, status, room, NO_REFUND);
  }

  private static String ids(UUID id) {
    return "{\"orderId\":\"%s\",\"pmsBookingId\":\"pms-1\"}".formatted(id);
  }

  private static String cancelledResult(UUID id) {
    return "{\"result\":\"CANCELLED\",\"orderId\":\"%s\",\"pmsBookingId\":\"pms-1\",\"booking\":null,\"funds\":%s}"
        .formatted(id, NO_REFUND);
  }

  private UUID openedPage() {
    var id = quoted();
    web.openPayment(customer, id, null);
    return id;
  }

  /** Another price of the same hotel, with its own quote and payment page. */
  private UUID quotedAgain(UUID replaces) {
    var id = ask(nextKey(), "SQUAD-9", replaces).orderId();
    dispatcher.dispatch();
    answerQuote(
        quoteReply()
            .replace(quoteId.toString(), UUID.randomUUID().toString())
            .replace(session.toString(), UUID.randomUUID().toString()));
    return id;
  }

  private static SeparateStay separateStay() {
    return new SeparateStay("SQUAD-9", 36000L, "USD");
  }

  private String createdResult(UUID id) {
    return "{\"result\":\"CREATED\",\"orderId\":\"%s\",\"pmsBookingId\":\"pms-1\",\"booking\":%s}"
        .formatted(id, stayRecord(id, "PENDING_APPROVAL"));
  }

  private static String unknown(UUID id) {
    return "{\"result\":\"OUTCOME_UNKNOWN\",\"orderId\":\"%s\",\"pmsBookingId\":\"pms-1\",\"booking\":null}"
        .formatted(id);
  }

  private static String refund(String status, String version) {
    return """
    {"movement":"OWNER_REFUND","status":"%s","amount":{"currency":"USD","value":"360.00"},"failureReason":%s%s}"""
        .formatted(status, status.equals("FAILED") ? "\"CARD_UNUSABLE\"" : "null", version);
  }

  private void outcome(UUID outcomeId, UUID id, String type, String fields) {
    receive(
        "pms.booking.outcome",
        """
        {"messageId":"%s","correlationId":"%s","type":"BookingOutcome","version":1,"source":"PMS",
         "squadCode":"SQUAD-10","sentAt":"2026-12-23T00:00:00Z","payload":{"outcomeId":"%s","type":"%s",
         "orderId":"%s","pmsBookingId":"pms-1","squadCode":"SQUAD-9","occurredAt":"2026-12-23T00:00:00Z",%s}}"""
            .formatted(UUID.randomUUID(), outcomeId, outcomeId, type, id, fields));
  }

  private void outcome(UUID id, String type, String fields) {
    outcome(UUID.randomUUID(), id, type, fields);
  }

  private void funds(UUID id, String status, int version) {
    outcome(
        id, "FUNDS_UPDATED", "\"version\":%d,\"funds\":%s".formatted(version, refund(status, "")));
  }

  private void cancelled(UUID id) {
    outcome(
        id,
        "BOOKING_CANCELLED",
        "\"status\":\"CANCELLED\",\"cancelledBy\":\"RECEPTIONIST\",\"reason\":\"Flooded\",\"version\":1,\"funds\":"
            + refund("PENDING", ""));
  }

  private void everythingIsDue() {
    jdbc.update("update commerce_partner_command set due_at=now()");
  }

  private void quoteExpired(int secondsAgo) {
    jdbc.update(
        "update commerce_partner_order set expires_at=now()-?*interval '1 second'", secondsAgo);
  }

  private String stored() {
    return jdbc.queryForObject(
        """
        select (select json_agg(o)::text from commerce_partner_order o)
          || coalesce((select json_agg(c)::text from commerce_partner_command c),'')
          || (select json_agg(r)::text from commerce_booking_request r)
        """,
        String.class);
  }

  private static void refused(
      String code, org.assertj.core.api.ThrowableAssert.ThrowingCallable c) {
    assertThatThrownBy(c)
        .isInstanceOfSatisfying(CommerceError.class, e -> assertThat(e.code()).isEqualTo(code));
  }

  // --- price ---

  @Test
  void aPriceRequestCarriesTheStayAndNoPersonalData() {
    var id = asked();
    dispatcher.dispatch();

    var message = requests(QUOTE).getFirst();
    var body = body(message);
    assertThat(message.key()).isEqualTo(room.toString());
    assertThat(body.get("type").asString()).isEqualTo("QuoteRequest");
    assertThat(body.get("version").asInt()).isEqualTo(1);
    assertThat(body.get("source").asString()).isEqualTo("CP");
    assertThat(body.get("squadCode").asString()).isEqualTo("SQUAD-10");
    assertThat(body.get("replyTo").asString()).isEqualTo("pms.booking.quote.response");
    assertThat(body.get("attempt").asInt()).isEqualTo(1);
    assertThat(Instant.parse(body.get("sentAt").asString())).isBefore(Instant.now().plusSeconds(1));
    assertThat(body.get("payload"))
        .isEqualTo(
            json.readTree(
                """
                {"roomId":"%s","squadCode":"SQUAD-9","checkIn":"2027-01-12","checkOut":"2027-01-15",
                 "quantity":1,"orderId":"%s","guests":{"adults":2,"children":0},
                 "successUrl":"http://localhost:3000/trips?partner=%s&payment=returned",
                 "cancelUrl":"http://localhost:3000/trips?partner=%s"}"""
                    .formatted(room, id, id, id)));
    assertThat(order(id).status()).isEqualTo("QUOTE_PENDING");
  }

  @ParameterizedTest
  @ValueSource(strings = {"SQUAD-4", "SQUAD-9"})
  void ownersReceiveDistinctReturnAddressesAtTheConfiguredHttpsPortal(String owner) {
    var secureWeb =
        new PartnerBookingController(
            new PartnerBookings(jdbc, tx, new CommerceRepository(jdbc), "https://portal.example"));
    var id =
        secureWeb
            .quote(customer, nextKey(), new QuoteRequest(stay(), owner, guest(), null))
            .orderId();
    dispatcher.dispatch();

    var payload = body(requests(QUOTE).getFirst()).get("payload");
    var returnUrl = "https://portal.example/trips?partner=" + id;
    assertThat(payload.get("squadCode").asString()).isEqualTo(owner);
    assertThat(payload.get("successUrl").asString()).isEqualTo(returnUrl + "&payment=returned");
    assertThat(payload.get("cancelUrl").asString()).isEqualTo(returnUrl);
    assertThat(secureWeb.get(customer, id).status()).isEqualTo("QUOTE_PENDING");
  }

  @Test
  void squadNineSandboxConfigurationDoesNotAcceptTheLivePaymentPage() {
    var id = asked();
    dispatcher.dispatch();
    var liveReply = quoteReply().replace("www.sandbox.paypal.com", "www.paypal.com");

    assertThatThrownBy(() -> answerQuote(liveReply)).isInstanceOf(IllegalArgumentException.class);
    assertThat(order(id).status()).isEqualTo("QUOTE_PENDING");
    assertThat(order(id).paymentOpened()).isFalse();
  }

  @Test
  void theOwnersPriceAndPolicyAreShownBeforeThePaymentLinkIsReleased() {
    var id = quoted();

    var order = order(id);
    assertThat(order.status()).isEqualTo("QUOTED");
    assertThat(order.amountMinor()).isEqualTo(36000);
    assertThat(order.currency()).isEqualTo("USD");
    assertThat(order.cancellationPolicy()).isEqualTo("Free cancellation before check-in.");
    assertThat(order.paymentStatus()).isEqualTo("UNPAID");
    assertThat(json.writeValueAsString(order)).doesNotContain("paypal");
    assertThat(web.openPayment(customer, id, null).paymentUrl())
        .isEqualTo("https://www.sandbox.paypal.com/checkoutnow?token=1");
    assertThat(web.list(customer)).extracting(Order::orderId).containsExactly(id);
  }

  @Test
  void pausedCheckoutsStartNothingNewAndKeepTheOldOrder() {
    var key = nextKey();
    var request = new QuoteRequest(stay(), "SQUAD-9", guest(), null);
    var id = web.quote(customer, key, request).orderId();
    dispatcher.dispatch();
    answerQuote(quoteReply());
    pauseCheckouts();

    refused("SERVICE_UNAVAILABLE", () -> ask(nextKey(), "SQUAD-9", null));
    refused("SERVICE_UNAVAILABLE", () -> ask(nextKey(), "SQUAD-9", id));
    refused("SERVICE_UNAVAILABLE", () -> web.openPayment(customer, id, null));
    assertThat(web.quote(customer, key, request).status()).isEqualTo("QUOTED");
    assertThat(web.list(customer)).hasSize(1);
  }

  @Test
  void pausedCheckoutsDoNotAskForAnUnansweredPriceAgain() {
    var key = nextKey();
    var request = new QuoteRequest(stay(), "SQUAD-9", guest(), null);
    var id = web.quote(customer, key, request).orderId();
    for (int attempt = 0; attempt < 5; attempt++) {
      everythingIsDue();
      dispatcher.dispatch();
    }
    assertThat(order(id).status()).isEqualTo("QUOTE_UNANSWERED");
    pauseCheckouts();

    refused("SERVICE_UNAVAILABLE", () -> web.quote(customer, key, request));
    assertThat(order(id).status()).isEqualTo("QUOTE_UNANSWERED");
  }

  @Test
  void pausedCheckoutsLetAnOpenedPaymentFinish() {
    var id = quoted();
    var page = web.openPayment(customer, id, null);
    pauseCheckouts();

    assertThat(web.openPayment(customer, id, null)).isEqualTo(page);
    assertThat(web.paymentReturn(customer, id).status()).isEqualTo("OUTCOME_UNKNOWN");
    assertThat(web.cancel(customer, id, null).cancellation()).isEqualTo("REQUESTED");
  }

  @Test
  void anUnansweredPriceIsResentThreeTimesThenWaitsForTheCustomer() {
    var key = nextKey();
    var stay = stay();
    var request = new QuoteRequest(stay, "SQUAD-9", guest(), null);
    var id = web.quote(customer, key, request).orderId();
    for (int tick = 0; tick < 6; tick++) {
      everythingIsDue();
      dispatcher.dispatch();
    }

    var bodies = requests(QUOTE).stream().map(this::body).toList();
    assertThat(bodies).extracting(b -> b.get("attempt").asInt()).containsExactly(1, 2, 3, 4);
    assertThat(bodies)
        .extracting(b -> b.get("correlationId"))
        .containsOnly(bodies.getFirst().get("correlationId"));
    assertThat(bodies)
        .extracting(b -> b.get("payload"))
        .containsOnly(bodies.getFirst().get("payload"));
    assertThat(bodies).extracting(b -> b.get("messageId")).doesNotHaveDuplicates();
    assertThat(order(id).status()).isEqualTo("QUOTE_UNANSWERED");

    assertThat(web.quote(customer, key, request).orderId()).isEqualTo(id);
    dispatcher.dispatch();
    var again = body(requests(QUOTE).getLast());
    assertThat(again.get("attempt").asInt()).isEqualTo(1);
    assertThat(again.get("correlationId")).isEqualTo(bodies.getFirst().get("correlationId"));
    assertThat(order(id).status()).isEqualTo("QUOTE_PENDING");
  }

  @Test
  void askingAgainByOrderNeedsNoGuestDetailsAndNeverReopensAnAnsweredPrice() {
    var id = asked();
    for (int tick = 0; tick < 6; tick++) {
      everythingIsDue();
      dispatcher.dispatch();
    }
    assertThat(order(id).status()).isEqualTo("QUOTE_UNANSWERED");

    assertThat(web.askAgain(customer, id).status()).isEqualTo("QUOTE_PENDING");
    dispatcher.dispatch();
    assertThat(requests(QUOTE)).hasSize(5);
    answerQuote(quoteReply());

    assertThat(web.askAgain(customer, id).status()).isEqualTo("QUOTED");
    everythingIsDue();
    dispatcher.dispatch();
    assertThat(requests(QUOTE)).hasSize(5);
    assertThatThrownBy(() -> web.askAgain(Ids.next(), id))
        .isInstanceOfSatisfying(
            CommerceError.class, error -> assertThat(error.code()).isEqualTo("NOT_FOUND"));
  }

  @Test
  void showsThatThePaymentPageWasOpenedBeforeAnyPaymentIsKnown() {
    var id = quoted();
    assertThat(order(id).paymentOpened()).isFalse();

    web.openPayment(customer, id, null);

    assertThat(order(id).paymentOpened()).isTrue();
    assertThat(order(id).paymentStatus()).isEqualTo("UNVERIFIED");
  }

  @Test
  void waitsTenSecondsPlusAGrowingPauseBetweenAttempts() {
    asked();
    for (int pause : List.of(12, 14, 18, 10)) {
      everythingIsDue();
      dispatcher.dispatch();
      assertThat(
              jdbc.queryForObject(
                  "select extract(epoch from due_at-sent_at)::int from commerce_partner_command",
                  Integer.class))
          .isEqualTo(pause);
      dispatcher.dispatch();
    }
    assertThat(requests(QUOTE)).hasSize(4);
  }

  @Test
  void aLatePriceIsKeptAndALaterErrorCannotReplaceIt() {
    var id = asked();
    for (int tick = 0; tick < 5; tick++) {
      everythingIsDue();
      dispatcher.dispatch();
    }
    answerQuote(quoteReply());
    assertThat(order(id).status()).isEqualTo("QUOTED");

    reply(QUOTE, error("Quote", "BOOKING_UNAVAILABLE", true, "null"));
    reply(QUOTE, error("Quote", "ROOM_NOT_FOUND", false, "null"));
    assertThat(order(id).status()).isEqualTo("QUOTED");
    everythingIsDue();
    dispatcher.dispatch();
    assertThat(requests(QUOTE)).hasSize(4);
  }

  @Test
  void aRetryableErrorShortensTheWaitAndAFinalOneEndsTheOrder() {
    var id = asked();
    dispatcher.dispatch();
    reply(
        QUOTE,
        error(
            "Quote", "BOOKING_UNAVAILABLE", true, "{\"reason\":\"PREVIOUS_SESSION_NOT_CLOSED\"}"));
    assertThat(order(id).failureCode()).isEqualTo("PREVIOUS_SESSION_NOT_CLOSED");
    assertThat(
            jdbc.queryForObject(
                "select due_at<now()+interval '3 seconds' from commerce_partner_command",
                Boolean.class))
        .isTrue();

    reply(QUOTE, error("Quote", "NOT_ENOUGH_ROOMS", false, "null"));
    assertThat(order(id).status()).isEqualTo("QUOTE_REFUSED");
    assertThat(order(id).failureCode()).isEqualTo("NOT_ENOUGH_ROOMS");
    assertThat(stored()).doesNotContain("Linh");
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "www.sandbox.paypal.com/|www.paypal.com.evil.example/",
        "https://www.sandbox|http://www.sandbox",
        "https://www.sandbox|https://x@www.sandbox",
        "paypal.com/|paypal.com:8443/",
        "OWNER_COLLECTED|PARTNER_COLLECTED",
        "\"nights\":3|\"nights\":2",
        "\"discount\":null|\"discount\":{\"value\":\"1.00\"}",
        "\"quantity\":1|\"quantity\":2",
        "2027-01-15|2027-01-16",
        "\"squadCode\":\"SQUAD-9\"|\"squadCode\":\"SQUAD-4\"",
        "\"value\":\"360.00\"|\"value\":\"360.001\"",
        "\"value\":\"360.00\"|\"value\":\"-360.00\"",
        "Free cancellation before check-in.|"
      })
  void aPriceThatBreaksTheAgreementIsNeverOffered(String agreed, String broken) {
    var id = asked();
    dispatcher.dispatch();
    var reply = quoteReply().replace(agreed, broken == null ? "" : broken);

    assertThatThrownBy(() -> answerQuote(reply)).isInstanceOf(IllegalArgumentException.class);
    assertThat(order(id).status()).isEqualTo("QUOTE_PENDING");
  }

  @ParameterizedTest
  @ValueSource(strings = {"EUR", "KRW"})
  void aFreshNonUsdPriceIsNeverOffered(String currency) {
    var id = asked();
    dispatcher.dispatch();
    var nonUsd = quoteReply().replace("\"USD\"", "\"" + currency + "\"");

    assertThatThrownBy(() -> answerQuote(nonUsd)).isInstanceOf(IllegalArgumentException.class);
    assertThat(order(id).status()).isEqualTo("QUOTE_PENDING");
    assertThat(order(id).currency()).isNull();
    assertThat(order(id).paymentOpened()).isFalse();
    refused("ORDER_CHANGED", () -> web.openPayment(customer, id, null));
    assertThat(web.paymentReturn(customer, id).status()).isEqualTo("QUOTE_PENDING");
    dispatcher.dispatch();
    assertThat(requests(CREATE)).isEmpty();

    // A correct reply to the same request can still be accepted.
    answerQuote(quoteReply());
    assertThat(order(id).status()).isEqualTo("QUOTED");
    assertThat(order(id).currency()).isEqualTo("USD");
    assertThat(order(id).amountMinor()).isEqualTo(36000);
  }

  @Test
  void anAlreadyStoredNonUsdPriceReconcilesInItsOriginalCurrency() {
    var id = quoted();
    // Emulate a previously accepted quote from before the USD admission guard.
    jdbc.update("update commerce_partner_order set currency='EUR' where id=?", id);
    answerQuote(quoteReply().replace("\"USD\"", "\"EUR\""));
    assertThat(order(id).currency()).isEqualTo("EUR");
    assertThat(order(id).amountMinor()).isEqualTo(36000);

    web.openPayment(customer, id, null);
    web.paymentReturn(customer, id);
    dispatcher.dispatch();
    assertThat(requests(CREATE)).hasSize(1);
    reply(CREATE, ok("BookingResult", createdResult(id).replace("\"USD\"", "\"EUR\"")));
    assertThat(order(id).paymentStatus()).isEqualTo("PAID");
    assertThat(order(id).currency()).isEqualTo("EUR");

    outcome(
        id,
        "BOOKING_CANCELLED",
        "\"status\":\"CANCELLED\",\"cancelledBy\":\"RECEPTIONIST\",\"version\":1,\"funds\":"
            + refund("PENDING", "").replace("\"USD\"", "\"EUR\""));
    assertThatThrownBy(
            () ->
                outcome(id, "FUNDS_UPDATED", "\"version\":2,\"funds\":" + refund("SUCCEEDED", "")))
        .isInstanceOf(IllegalArgumentException.class);
    assertThat(order(id).paymentStatus()).isEqualTo("REFUND_PENDING");
    outcome(
        id,
        "FUNDS_UPDATED",
        "\"version\":2,\"funds\":" + refund("SUCCEEDED", "").replace("\"USD\"", "\"EUR\""));
    assertThat(order(id).status()).isEqualTo("CANCELLED");
    assertThat(order(id).paymentStatus()).isEqualTo("REFUNDED");
    assertThat(order(id).currency()).isEqualTo("EUR");
    assertThat(order(id).refundAmountMinor()).isEqualTo(36000);
  }

  @ParameterizedTest
  @CsvSource({"https://checkout.stripe.com/c/pay/1,true", "https://www.sandbox.paypal.com/x,false"})
  void squadFourTakesPaymentOnlyOnStripe(String page, boolean isAgreed) {
    var id = ask(nextKey(), "SQUAD-4", null).orderId();
    dispatcher.dispatch();
    var reply =
        quoteReply()
            .replace("SQUAD-9", "SQUAD-4")
            .replace("https://www.sandbox.paypal.com/checkoutnow?token=1", page);

    if (isAgreed) answerQuote(reply);
    else assertThatThrownBy(() -> answerQuote(reply)).isInstanceOf(IllegalArgumentException.class);
    assertThat(order(id).status()).isEqualTo(isAgreed ? "QUOTED" : "QUOTE_PENDING");
  }

  @Test
  void aRequestIsCheckedBeforeAnythingIsSent() {
    for (var bad :
        List.of(
            new QuoteRequest(stay(), "SQUAD-10", guest(), null),
            new QuoteRequest(stay(), "SQUAD-9", null, null),
            new QuoteRequest(
                stay(), "SQUAD-9", new Guest(" ", "a@b.example", "+84901234567", "VN"), null),
            new QuoteRequest(
                stay(), "SQUAD-9", new Guest("Linh", "nobody", "+84901234567", "VN"), null),
            new QuoteRequest(
                stay(), "SQUAD-9", new Guest("Linh", "a@b.example", "0901234567", "VN"), null),
            new QuoteRequest(
                stay(), "SQUAD-9", new Guest("Linh", "a@b.example", "+84901234567", "XX"), null),
            new QuoteRequest(null, "SQUAD-9", guest(), null),
            new QuoteRequest(
                new Stay(
                    Ids.next(),
                    room,
                    "VN-HAN",
                    LocalDate.parse("2027-01-01"),
                    LocalDate.parse("2027-02-01"),
                    1,
                    2,
                    0),
                "SQUAD-9",
                guest(),
                null))) refused("VALIDATION_FAILED", () -> web.quote(customer, nextKey(), bad));
    dispatcher.dispatch();
    assertThat(sent).isEmpty();
  }

  @Test
  void anotherCustomerCannotSeeOrUseAnOrder() {
    var id = quoted();
    var stranger = Ids.next();
    assertThat(web.list(stranger)).isEmpty();
    refused("NOT_FOUND", () -> web.get(stranger, id));
    refused("NOT_FOUND", () -> web.openPayment(stranger, id, null));
    refused("NOT_FOUND", () -> web.paymentReturn(stranger, id));
    refused("NOT_FOUND", () -> web.cancel(stranger, id, new Cancellation(null)));
    refused(
        "NOT_FOUND",
        () -> web.quote(stranger, nextKey(), new QuoteRequest(stay(), "SQUAD-9", guest(), id)));
  }

  // --- create ---

  @Test
  void returningFromPaymentQueuesOneCreateWithOnlyTheAgreedGuestFields() {
    var id = booking();
    web.paymentReturn(customer, id);
    dispatcher.dispatch();

    assertThat(requests(CREATE)).hasSize(1);
    var message = requests(CREATE).getFirst();
    assertThat(message.key()).isEqualTo(id.toString());
    assertThat(body(message).get("type").asString()).isEqualTo("BookingRequest");
    assertThat(body(message).get("replyTo").asString()).isEqualTo("pms.booking.create.response");
    assertThat(body(message).get("payload"))
        .isEqualTo(
            json.readTree(
                """
                {"orderId":"%s","quoteId":"%s","customer":{"fullName":"Linh Nguyen",
                 "email":"linh@mail.example","phone":"+84901234567","countryCode":"VN"},"roomId":"%s",
                 "squadCode":"SQUAD-9","checkIn":"2027-01-12","checkOut":"2027-01-15","quantity":1,
                 "adults":2,"children":0,"payment":{"mode":"OWNER_COLLECTED","paymentSessionId":"%s"}}"""
                    .formatted(id, quoteId, room, session)));
    assertThat(order(id).status()).isEqualTo("OUTCOME_UNKNOWN");
    assertThat(order(id).paymentStatus()).isEqualTo("UNVERIFIED");
  }

  @Test
  void aCreatedStayIsRecordedAndTheGuestDetailsAreErased() {
    var id = created();

    var order = order(id);
    assertThat(order.status()).isEqualTo("PENDING_APPROVAL");
    assertThat(order.paymentStatus()).isEqualTo("PAID");
    assertThat(order.pmsBookingId()).isEqualTo("pms-1");
    assertThat(order.bookingId()).isEqualTo(reservation);
    assertThat(stored()).doesNotContain("Linh").doesNotContain("linh@").doesNotContain("+8490");
    everythingIsDue();
    dispatcher.dispatch();
    assertThat(requests(CREATE)).hasSize(1);
  }

  @Test
  void theCreateIsSentWithoutTheBrowserOnlyWhenThePaymentPageWasOpened() {
    var opened = quoted();
    web.openPayment(customer, opened, null);
    jdbc.update(
        "update commerce_partner_order set quote_id=gen_random_uuid(),payment_session_id=gen_random_uuid()");
    var ignored = quoted();
    bookings.closeExpiredQuotes();
    assertThat(order(opened).status()).isEqualTo("QUOTED");

    quoteExpired(1);
    bookings.closeExpiredQuotes();
    dispatcher.dispatch();

    assertThat(requests(CREATE)).extracting(ProducerRecord::key).containsExactly(opened.toString());
    assertThat(order(ignored).status()).isEqualTo("EXPIRED");
    refused("QUOTE_EXPIRED", () -> web.openPayment(customer, ignored, null));
  }

  @Test
  void noCreateIsStartedAfterTheAgreedWindow() {
    var closed = quoted();
    web.openPayment(customer, closed, null);
    quoteExpired(181);
    assertThat(web.paymentReturn(customer, closed).status()).isEqualTo("QUOTED");
    bookings.closeExpiredQuotes();
    assertThat(order(closed).status()).isEqualTo("EXPIRED");

    jdbc.update("update commerce_partner_order set quote_id=null,payment_session_id=null");
    var stopped = quoted();
    web.openPayment(customer, stopped, separateStay());
    web.paymentReturn(customer, stopped);
    quoteExpired(181);
    dispatcher.dispatch();
    assertThat(requests(CREATE)).isEmpty();
    assertThat(order(stopped).status()).isEqualTo("NOT_BOOKED");
    assertThat(order(stopped).failureCode()).isEqualTo("CREATE_WINDOW_MISSED");
    assertThat(stored()).doesNotContain("Linh");
  }

  @Test
  void theRecoveryJobStartsACreateOnlyInTheFirstMinuteButTheCustomerStillCan() {
    var id = quoted();
    web.openPayment(customer, id, null);
    quoteExpired(61);
    bookings.closeExpiredQuotes();
    assertThat(order(id).status()).isEqualTo("QUOTED");

    web.paymentReturn(customer, id);
    dispatcher.dispatch();
    assertThat(requests(CREATE)).hasSize(1);
  }

  @Test
  void aRestartSendsTheSameCreateAgain() {
    var id = booking();
    var restarted = new PmsDispatcher(jdbc, tx, kafka);
    everythingIsDue();
    restarted.dispatch();

    var bodies = requests(CREATE).stream().map(this::body).toList();
    assertThat(bodies).hasSize(2);
    assertThat(bodies.getLast().get("payload")).isEqualTo(bodies.getFirst().get("payload"));
    assertThat(bodies.getLast().get("correlationId"))
        .isEqualTo(bodies.getFirst().get("correlationId"));
    assertThat(order(id).status()).isEqualTo("OUTCOME_UNKNOWN");
  }

  @Test
  void anUnansweredCreateStaysOpenUntilTheOutcomeArrives() {
    var id = booking();
    for (int tick = 0; tick < 6; tick++) {
      everythingIsDue();
      dispatcher.dispatch();
    }
    assertThat(requests(CREATE)).hasSize(4);
    assertThat(order(id).status()).isEqualTo("OUTCOME_UNKNOWN");
    assertThat(order(id).paymentStatus()).isEqualTo("UNVERIFIED");
    assertThat(stored()).doesNotContain("Linh");

    outcome(
        id,
        "CREATE_RESOLVED",
        "\"result\":\"CREATED\",\"status\":\"PENDING_APPROVAL\",\"booking\":"
            + stayRecord(id, "PENDING_APPROVAL"));
    assertThat(order(id).status()).isEqualTo("PENDING_APPROVAL");
    assertThat(order(id).bookingId()).isEqualTo(reservation);
  }

  @Test
  void resendsStopFortyFourSecondsAfterTheWindowEvenIfTheBrokerWasDown() {
    var id = booking();
    quoteExpired(225);
    everythingIsDue();
    dispatcher.dispatch();
    assertThat(requests(CREATE)).hasSize(1);
    assertThat(order(id).status()).isEqualTo("OUTCOME_UNKNOWN");
  }

  @Test
  void aCreateThatReachedTheBrokerIsStillResentAfterTheWindow() {
    booking();
    quoteExpired(220);
    everythingIsDue();
    dispatcher.dispatch();
    assertThat(requests(CREATE)).hasSize(2);
  }

  @Test
  void anOutageNeverTurnsIntoALateFirstCreate() {
    var id = quoted();
    web.openPayment(customer, id, null);
    web.paymentReturn(customer, id);
    brokerRefuses();
    dispatcher.dispatch();
    quoteExpired(181);
    brokerAccepts();
    everythingIsDue();
    dispatcher.dispatch();

    assertThat(requests(CREATE)).isEmpty();
    // The broker may have kept the message it did not acknowledge, so nothing is certain yet.
    assertThat(order(id).status()).isEqualTo("OUTCOME_UNKNOWN");
    assertThat(stored()).doesNotContain("Linh");

    // The PMS never saw a create, so it accepts a cancellation at once.
    web.cancel(customer, id, null);
    dispatcher.dispatch();
    reply(
        CANCEL,
        ok(
            "CancellationResult",
            "{\"result\":\"CANCELLED\",\"orderId\":\"%s\",\"pmsBookingId\":\"pms-1\",\"booking\":null,\"funds\":%s}"
                .formatted(id, NO_REFUND)));
    assertThat(order(id).status()).isEqualTo("CANCELLED");
  }

  @Test
  void aCreateGoesBeforeOlderPriceRequests() {
    var id = quoted();
    web.openPayment(customer, id, null);
    asked();
    web.paymentReturn(customer, id);
    dispatcher.dispatch();
    assertThat(sent).extracting(ProducerRecord::topic).element(1).isEqualTo(CREATE + ".request");
  }

  @Test
  void theOutcomeCanBeTheFirstToSayThatNothingWasPaid() {
    var id = booking();
    web.cancel(customer, id, null);
    outcome(
        id,
        "CREATE_RESOLVED",
        "\"result\":\"FAILED\",\"failureCode\":\"PAYMENT_NOT_COMPLETED\",\"funds\":" + NO_REFUND);
    assertThat(order(id).status()).isEqualTo("NOT_BOOKED");
    assertThat(order(id).paymentStatus()).isEqualTo("UNPAID");
    assertThat(order(id).cancellation()).isNull();
    everythingIsDue();
    dispatcher.dispatch();
    assertThat(requests(CREATE)).hasSize(1);
    assertThat(requests(CANCEL)).isEmpty();
  }

  @Test
  void anOutcomeCarriesItsRefundVersionOnlyBesideTheFunds() {
    var id = booking();
    var stay =
        stayRecord(id, "CANCELLED")
            .replace(
                "\"status\":\"CANCELLED\"", "\"status\":\"CANCELLED\",\"cancelledBy\":\"CUSTOMER\"")
            .replace(NO_REFUND, refund("PENDING", ""));
    outcome(
        id,
        "CREATE_RESOLVED",
        "\"result\":\"CREATED\",\"booking\":%s,\"version\":2,\"funds\":%s"
            .formatted(stay, refund("SUCCEEDED", "")));
    assertThat(order(id).status()).isEqualTo("CANCELLED");
    assertThat(order(id).paymentStatus()).isEqualTo("REFUNDED");
  }

  @Test
  void anUnknownResultEndsTheResendsButNotTheOrder() {
    var id = booking();
    reply(CREATE, ok("BookingResult", unknown(id)));
    everythingIsDue();
    dispatcher.dispatch();
    assertThat(requests(CREATE)).hasSize(1);
    assertThat(order(id).status()).isEqualTo("OUTCOME_UNKNOWN");
    assertThat(order(id).pmsBookingId()).isEqualTo("pms-1");

    reply(CREATE, ok("BookingResult", createdResult(id)));
    assertThat(order(id).status()).isEqualTo("PENDING_APPROVAL");
  }

  @Test
  void aRefusedCreateEndsTheOrderAndTheOwnersRefundFollows() {
    var id = booking();
    reply(
        CREATE,
        error(
            "BookingResult",
            "NOT_ENOUGH_ROOMS",
            false,
            "{\"orderId\":\"%s\",\"pmsBookingId\":\"pms-1\"}".formatted(id)));
    assertThat(order(id).status()).isEqualTo("NOT_BOOKED");
    assertThat(order(id).failureCode()).isEqualTo("NOT_ENOUGH_ROOMS");
    assertThat(order(id).paymentStatus()).isEqualTo("UNVERIFIED");

    outcome(
        id,
        "CREATE_RESOLVED",
        "\"result\":\"FAILED\",\"failureCode\":\"NOT_ENOUGH_ROOMS\",\"version\":1,\"funds\":"
            + refund("PENDING", ""));
    assertThat(order(id).failureCode()).isEqualTo("NOT_ENOUGH_ROOMS");
    assertThat(order(id).paymentStatus()).isEqualTo("REFUND_PENDING");
    assertThat(jdbc.queryForObject("select count(*) from commerce_payment", Integer.class))
        .isZero();
  }

  @Test
  void anUnacknowledgedSendMayHaveArrivedSoItUsesAnAttempt() {
    var key = nextKey();
    var request = new QuoteRequest(stay(), "SQUAD-9", guest(), null);
    var id = web.quote(customer, key, request).orderId();
    brokerRefuses();
    dispatcher.dispatch();
    brokerAccepts();
    for (int tick = 0; tick < 5; tick++) {
      everythingIsDue();
      dispatcher.dispatch();
    }

    assertThat(requests(QUOTE).stream().map(this::body))
        .extracting(b -> b.get("attempt").asInt())
        .containsExactly(2, 3, 4);
    assertThat(order(id).status()).isEqualTo("QUOTE_UNANSWERED");
  }

  @Test
  void aCreateTheBrokerNeverAcknowledgedStaysUnknownAfterFourAttempts() {
    var id = openedPage();
    web.paymentReturn(customer, id);
    brokerRefuses();
    for (int tick = 0; tick < 6; tick++) {
      everythingIsDue();
      dispatcher.dispatch();
    }
    brokerAccepts();
    everythingIsDue();
    new PmsDispatcher(jdbc, tx, kafka).dispatch();
    web.paymentReturn(customer, id);
    bookings.closeExpiredQuotes();
    dispatcher.dispatch();

    assertThat(requests(CREATE)).isEmpty();
    assertThat(order(id).status()).isEqualTo("OUTCOME_UNKNOWN");
    assertThat(order(id).paymentStatus()).isEqualTo("UNVERIFIED");
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "NOT_ENOUGH_ROOMS|BOOKING_NOT_FOUND",
        "NOT_ENOUGH_ROOMS|NOT_CREATED",
        "NOT_ENOUGH_ROOMS|SOMETHING_NEW",
        "\"retryable\":false|\"retryable\":true",
        "\"pmsBookingId\":\"pms-1\"|\"pmsBookingId\":null",
        "\"pmsBookingId\":\"pms-1\"|\"pmsBookingId\":\"pms-2\"",
        "ORDER|11111111-1111-4111-8111-111111111111",
        "\"orderId\":\"ORDER\"|\"orderId\":null"
      })
  void aRefusalOutsideTheAgreementLeavesAPaidOrderUnknown(String agreed, String broken) {
    var id = booking();
    reply(CREATE, ok("BookingResult", unknown(id)));
    var refusal =
        error("BookingResult", "NOT_ENOUGH_ROOMS", false, ids(id).replace(id.toString(), "ORDER"))
            .replace(agreed, broken)
            .replace("ORDER", id.toString());

    assertThatThrownBy(() -> reply(CREATE, refusal)).isInstanceOf(IllegalArgumentException.class);
    assertThat(order(id).status()).isEqualTo("OUTCOME_UNKNOWN");
    assertThat(order(id).failureCode()).isNull();
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "ROOM_NOT_FOUND",
        "QUOTE_NOT_FOUND",
        "QUOTE_EXPIRED",
        "QUOTE_MISMATCH",
        "QUOTE_SUPERSEDED",
        "INVALID_REQUEST",
        "QUANTITY_EXCEEDS_GUESTS",
        "PAYMENT_NOT_COMPLETED",
        "PAYMENT_AMOUNT_MISMATCH",
        "NOT_ENOUGH_ROOMS"
      })
  void anAgreedRefusalEndsTheBookingAndLeavesTheMoneyToTheOwner(String code) {
    var id = booking();
    reply(CREATE, error("BookingResult", code, false, ids(id)));
    assertThat(order(id).status()).isEqualTo("NOT_BOOKED");
    assertThat(order(id).failureCode()).isEqualTo(code);

    funds(id, "PENDING", 1);
    assertThat(order(id).status()).isEqualTo("NOT_BOOKED");
    assertThat(order(id).paymentStatus()).isEqualTo("REFUND_PENDING");
  }

  @Test
  void anUnusedPaymentEndsTheCreateOnlyAfterItsFullRefund() {
    var id = booking();
    for (var refund :
        List.of(
            refund("PENDING", ""),
            refund("FAILED", ""),
            refund("SUCCEEDED", "").replace("360.00", "100.00")))
      assertThatThrownBy(() -> notCreated(id, 1, refund))
          .isInstanceOf(IllegalArgumentException.class);
    funds(id, "PENDING", 1);
    assertThatThrownBy(() -> notCreated(id, 1, NO_REFUND))
        .isInstanceOf(IllegalArgumentException.class);
    funds(id, "SUCCEEDED", 2);
    assertThat(order(id).status()).isEqualTo("OUTCOME_UNKNOWN");
    assertThat(order(id).paymentStatus()).isEqualTo("REFUNDED");

    notCreated(id, 2, refund("SUCCEEDED", ""));
    assertThat(order(id).status()).isEqualTo("NOT_BOOKED");
    assertThat(order(id).failureCode()).isEqualTo("NOT_CREATED");
    assertThat(order(id).paymentStatus()).isEqualTo("REFUNDED");
  }

  @Test
  void aCreateThatHeldNoPaymentEndsWithoutARefund() {
    var id = booking();
    notCreated(id, 1, NO_REFUND);
    assertThat(order(id).status()).isEqualTo("NOT_BOOKED");
    // No refund does not prove that nothing was paid, so later news still counts.
    assertThat(order(id).paymentStatus()).isEqualTo("UNVERIFIED");
    funds(id, "PENDING", 2);
    assertThat(order(id).paymentStatus()).isEqualTo("REFUND_PENDING");
  }

  private void notCreated(UUID id, int version, String funds) {
    outcome(
        id,
        "CREATE_RESOLVED",
        "\"result\":\"FAILED\",\"failureCode\":\"NOT_CREATED\",\"version\":%d,\"funds\":%s"
            .formatted(version, funds));
  }

  @Test
  void aBookingOutcomeMustNameItsPmsBooking() {
    var id = booking();
    assertThatThrownBy(
            () ->
                outcome(
                    id,
                    "CREATE_RESOLVED",
                    "\"pmsBookingId\":null,\"result\":\"FAILED\",\"failureCode\":\"NOT_ENOUGH_ROOMS\""))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(
            () -> outcome(id, "CREATE_RESOLVED", "\"result\":\"FAILED\",\"failureCode\":\"LOST\""))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(
            () ->
                reply(CREATE, ok("BookingResult", createdResult(id).replace("\"pms-1\"", "null"))))
        .isInstanceOf(IllegalArgumentException.class);
    assertThat(order(id).status()).isEqualTo("OUTCOME_UNKNOWN");

    // A refund of an unused payment can come before the PMS read any create.
    outcome(
        id,
        "FUNDS_UPDATED",
        "\"pmsBookingId\":null,\"version\":1,\"funds\":" + refund("PENDING", ""));
    assertThat(order(id).paymentStatus()).isEqualTo("REFUND_PENDING");
  }

  @Test
  void aBookingIdThatComesWithThePriceIsKept() {
    var id = asked();
    dispatcher.dispatch();
    answerQuote(quoteReply().replaceFirst("\\{", "{\"pmsBookingId\":\"pms-1\","));
    assertThat(order(id).pmsBookingId()).isEqualTo("pms-1");

    web.openPayment(customer, id, null);
    web.cancel(customer, id, null);
    dispatcher.dispatch();
    assertThat(body(requests(CANCEL).getFirst()).get("payload").get("pmsBookingId").asString())
        .isEqualTo("pms-1");
  }

  // --- replacing a quote ---

  @Test
  void replacingAQuoteClosesTheEarlierOrderBeforeTheOwnerIsAsked() {
    var first = quoted();
    web.openPayment(customer, first, null);
    var second = ask(nextKey(), "SQUAD-9", first).orderId();
    dispatcher.dispatch();

    assertThat(body(requests(QUOTE).getLast()).get("payload").get("replacesOrderId").asString())
        .isEqualTo(first.toString());
    assertThat(order(first).status()).isEqualTo("SUPERSEDED");
    assertThat(order(second).replacesOrderId()).isEqualTo(first);
    // The old tab returns after paying, and the recovery job runs.
    assertThat(web.paymentReturn(customer, first).status()).isEqualTo("SUPERSEDED");
    quoteExpired(1);
    bookings.closeExpiredQuotes();
    dispatcher.dispatch();
    assertThat(requests(CREATE)).isEmpty();
    refused("ORDER_CHANGED", () -> web.openPayment(customer, first, null));

    funds(first, "PENDING", 1);
    assertThat(order(first).paymentStatus()).isEqualTo("REFUND_PENDING");
    assertThat(order(first).status()).isEqualTo("SUPERSEDED");
  }

  @Test
  void aPaymentReturnAndAReplacementAtTheSameMomentHaveOneWinner() throws Exception {
    var id = quoted();
    web.openPayment(customer, id, null);
    var returning = new CompletableFuture<Order>();
    var replacing = new CompletableFuture<Order>();
    tx.executeWithoutResult(
        ignored -> {
          jdbc.queryForList("select id from commerce_partner_order where id=? for update", id);
          returning.completeAsync(() -> web.paymentReturn(customer, id));
          replacing.completeAsync(() -> ask(nextKey(), "SQUAD-9", id));
          awaitBlocked(2);
        });
    returning.get(10, TimeUnit.SECONDS);
    boolean isReplaced =
        replacing.handle((order, failure) -> failure == null).get(10, TimeUnit.SECONDS);
    int creates =
        jdbc.queryForObject(
            "select count(*) from commerce_partner_command where kind='CREATE'", Integer.class);
    assertThat(creates).isEqualTo(isReplaced ? 0 : 1);
    assertThat(order(id).status()).isEqualTo(isReplaced ? "SUPERSEDED" : "OUTCOME_UNKNOWN");
  }

  @Test
  void aRequestThatAnotherInstanceHoldsIsLeftToIt() throws Exception {
    var id = asked();
    var other = new CompletableFuture<Void>();
    tx.executeWithoutResult(
        ignored -> {
          jdbc.queryForList("select id from commerce_partner_order where id=? for update", id);
          other.completeAsync(
              () -> {
                dispatcher.dispatch();
                return null;
              });
          assertThat(other).succeedsWithin(Duration.ofSeconds(5));
        });
    assertThat(sent).isEmpty();
    dispatcher.dispatch();
    assertThat(sent).hasSize(1);
  }

  private void awaitBlocked(int sessions) {
    long end = System.nanoTime() + Duration.ofSeconds(10).toNanos();
    while (jdbc.queryForObject("select count(*) from pg_locks where not granted", Integer.class)
        < sessions) {
      if (System.nanoTime() > end) throw new AssertionError("Nobody waits for the order");
      Thread.onSpinWait();
    }
  }

  @Test
  void anOrderBeingBookedCannotBeReplaced() {
    var id = booking();
    refused("ORDER_ALREADY_BOOKING", () -> ask(nextKey(), "SQUAD-9", id));
    refused("ORDER_CHANGED", () -> ask(nextKey(), "SQUAD-9", asked()));
  }

  @Test
  void anotherOwnerIsNotToldAboutTheEarlierOrder() {
    var first = quoted();
    ask(nextKey(), "SQUAD-4", first);
    dispatcher.dispatch();
    assertThat(body(requests(QUOTE).getLast()).get("payload").has("replacesOrderId")).isFalse();
    assertThat(order(first).status()).isEqualTo("SUPERSEDED");
  }

  @Test
  void anotherOwnerWaitsUntilTheOpenedPaymentPageIsSettled() {
    var first = openedPage();
    refused("PREVIOUS_PAYMENT_OPEN", () -> ask(nextKey(), "SQUAD-4", first));
    assertThat(order(first).status()).isEqualTo("QUOTED");
    assertThat(web.list(customer)).hasSize(1);

    // Nobody returns. The recovery job makes the owner close the page and say what was paid.
    quoteExpired(1);
    bookings.closeExpiredQuotes();
    refused("ORDER_ALREADY_BOOKING", () -> ask(nextKey(), "SQUAD-4", first));
    dispatcher.dispatch();
    reply(CREATE, error("BookingResult", "PAYMENT_NOT_COMPLETED", false, ids(first)));
    assertThat(order(first).paymentStatus()).isEqualTo("UNPAID");

    assertThat(ask(nextKey(), "SQUAD-4", null).status()).isEqualTo("QUOTE_PENDING");
    // The old tab comes back afterwards.
    assertThat(web.paymentReturn(customer, first).status()).isEqualTo("NOT_BOOKED");
    refused("ORDER_CHANGED", () -> web.openPayment(customer, first, null));
    dispatcher.dispatch();
    assertThat(requests(CREATE)).hasSize(1);
  }

  @Test
  void aLatePaymentToTheFirstOwnerIsRefundedThereOnly() {
    var first = openedPage();
    refused("PREVIOUS_PAYMENT_OPEN", () -> ask(nextKey(), "SQUAD-4", first));
    web.paymentReturn(customer, first);
    dispatcher.dispatch();
    reply(CREATE, error("BookingResult", "QUOTE_EXPIRED", false, ids(first)));
    funds(first, "PENDING", 1);
    funds(first, "SUCCEEDED", 2);
    funds(first, "SUCCEEDED", 2);

    assertThat(order(first).status()).isEqualTo("NOT_BOOKED");
    assertThat(order(first).paymentStatus()).isEqualTo("REFUNDED");
    assertThat(web.list(customer)).hasSize(1);
    assertThat(jdbc.queryForObject("select count(*) from commerce_payment", Integer.class))
        .isZero();
  }

  @Test
  void aLatePaymentToTheFirstOwnerCanStillBookThatOrder() {
    var first = openedPage();
    refused("PREVIOUS_PAYMENT_OPEN", () -> ask(nextKey(), "SQUAD-4", first));
    quoteExpired(1);
    bookings.closeExpiredQuotes();
    dispatcher.dispatch();
    reply(CREATE, ok("BookingResult", createdResult(first)));

    assertThat(order(first).bookingId()).isNotNull();
    refused("ORDER_ALREADY_BOOKING", () -> ask(nextKey(), "SQUAD-4", first));
    assertThat(web.list(customer)).hasSize(1);
  }

  @Test
  void twoReplacementsAtTheSameMomentLeaveOneNewOrder() throws Exception {
    var id = quoted();
    var one = new CompletableFuture<Boolean>();
    var other = new CompletableFuture<Boolean>();
    tx.executeWithoutResult(
        ignored -> {
          jdbc.queryForList("select id from commerce_partner_order where id=? for update", id);
          one.completeAsync(() -> succeeds(() -> ask(nextKey(), "SQUAD-4", id)));
          other.completeAsync(() -> succeeds(() -> ask(nextKey(), "SQUAD-9", id)));
          awaitBlocked(2);
        });
    assertThat(one.get(10, TimeUnit.SECONDS)).isNotEqualTo(other.get(10, TimeUnit.SECONDS));
    assertThat(order(id).status()).isEqualTo("SUPERSEDED");
    assertThat(web.list(customer)).hasSize(2);
  }

  @Test
  void aRefundedEarlierOrderNoLongerHoldsUpAnotherOwner() {
    var first = openedPage();
    quoteExpired(181);
    bookings.closeExpiredQuotes();
    assertThat(order(first).status()).isEqualTo("EXPIRED");
    refused("PREVIOUS_PAYMENT_OPEN", () -> ask(nextKey(), "SQUAD-4", first));

    funds(first, "PENDING", 1);
    refused("PREVIOUS_PAYMENT_OPEN", () -> ask(nextKey(), "SQUAD-4", first));
    funds(first, "SUCCEEDED", 2);
    assertThat(ask(nextKey(), "SQUAD-4", first).status()).isEqualTo("QUOTE_PENDING");
  }

  @Test
  void onlyAFullRefundSettlesTheEarlierOrderForAnotherOwner() {
    var first = openedPage();
    quoteExpired(181);
    bookings.closeExpiredQuotes();
    outcome(
        first,
        "FUNDS_UPDATED",
        "\"version\":1,\"funds\":" + refund("SUCCEEDED", "").replace("360.00", "100.00"));
    refused("PREVIOUS_PAYMENT_OPEN", () -> ask(nextKey(), "SQUAD-4", first));
    var restarted =
        new PartnerBookings(jdbc, tx, new CommerceRepository(jdbc), "http://localhost:3000");
    var request = new QuoteRequest(stay(), "SQUAD-4", guest(), first);
    refused("PREVIOUS_PAYMENT_OPEN", () -> restarted.quote(customer, nextKey(), request));

    funds(first, "SUCCEEDED", 2);
    assertThat(restarted.quote(customer, nextKey(), request).status()).isEqualTo("QUOTE_PENDING");
  }

  @Test
  void aRefundThatFailedAfterAllNoLongerSettlesTheEarlierOrder() {
    var first = openedPage();
    quoteExpired(181);
    bookings.closeExpiredQuotes();
    funds(first, "SUCCEEDED", 1);
    funds(first, "FAILED", 2);
    refused("PREVIOUS_PAYMENT_OPEN", () -> ask(nextKey(), "SQUAD-4", first));
  }

  @Test
  void anOpenedPageIsUnverifiedUntilTheOwnerSaysNothingWasPaid() {
    var id = quoted();
    assertThat(order(id).paymentStatus()).isEqualTo("UNPAID");
    web.openPayment(customer, id, null);
    assertThat(order(id).status()).isEqualTo("QUOTED");
    assertThat(order(id).paymentStatus()).isEqualTo("UNVERIFIED");

    web.paymentReturn(customer, id);
    dispatcher.dispatch();
    reply(CREATE, error("BookingResult", "PAYMENT_NOT_COMPLETED", false, ids(id)));
    assertThat(order(id).paymentStatus()).isEqualTo("UNPAID");
  }

  // --- a separate stay ---

  @Test
  void leavingOutTheEarlierOrderDoesNotGetAroundItsOpenPaymentPage() {
    var first = openedPage();
    refused("PREVIOUS_PAYMENT_OPEN", () -> ask(nextKey(), "SQUAD-4", first));
    var second = quotedAgain(null);
    // Its price comes from the other owner. This test can only produce prices of Squad 9.
    jdbc.update("update commerce_partner_order set squad_code='SQUAD-4' where id=?", second);
    refused("SEPARATE_STAY_UNCONFIRMED", () -> web.openPayment(customer, second, null));

    // A reload and a restart remember nothing that could count as consent.
    var restarted =
        new PartnerBookings(jdbc, tx, new CommerceRepository(jdbc), "http://localhost:3000");
    refused("SEPARATE_STAY_UNCONFIRMED", () -> restarted.openPayment(customer, second, null));
    web.paymentReturn(customer, second);
    assertThat(order(second).status()).isEqualTo("QUOTED");
    assertThat(order(second).paymentStatus()).isEqualTo("UNPAID");
  }

  @Test
  void aSeparateStayOpensOnceItsExactPriceIsConfirmed() {
    var first = openedPage();
    var second = quotedAgain(null);
    for (var other :
        List.of(
            new SeparateStay("SQUAD-4", 36000L, "USD"),
            new SeparateStay("SQUAD-9", 35000L, "USD"),
            new SeparateStay("SQUAD-9", 36000L, "EUR"),
            new SeparateStay(null, null, null)))
      refused("SEPARATE_STAY_UNCONFIRMED", () -> web.openPayment(customer, second, other));

    assertThat(web.openPayment(customer, second, separateStay()).paymentUrl()).isNotBlank();
    // Both pages were chosen now, so going back to either needs no new question.
    assertThat(web.openPayment(customer, second, null).paymentUrl()).isNotBlank();
    assertThat(web.openPayment(customer, first, null).paymentUrl()).isNotBlank();
    assertThat(order(first).status()).isEqualTo("QUOTED");
  }

  @Test
  void twoStaysOpenedAtTheSameMomentNeedOneConfirmation() throws Exception {
    var one = quoted();
    var other = quotedAgain(null);
    var first = new CompletableFuture<Boolean>();
    var second = new CompletableFuture<Boolean>();
    tx.executeWithoutResult(
        ignored -> {
          jdbc.queryForList("select id from commerce_partner_order order by id for update");
          first.completeAsync(() -> succeeds(() -> web.openPayment(customer, one, null)));
          second.completeAsync(() -> succeeds(() -> web.openPayment(customer, other, null)));
          awaitBlocked(2);
        });
    assertThat(first.get(10, TimeUnit.SECONDS)).isNotEqualTo(second.get(10, TimeUnit.SECONDS));
  }

  @Test
  void aReplacementFromTheSameOwnerNeedsNoSeparateConsent() {
    var second = quotedAgain(openedPage());
    web.openPayment(customer, second, null);
    var third = quotedAgain(second);
    assertThat(web.openPayment(customer, third, null).paymentUrl()).isNotBlank();
  }

  @Test
  void aPageItsOwnerClosedForANewPriceNeedsNoSeparateConsent() {
    var booked = quotedAgain(openedPage());
    web.openPayment(customer, booked, null);
    web.paymentReturn(customer, booked);
    dispatcher.dispatch();
    reply(CREATE, ok("BookingResult", createdResult(booked)));
    assertThat(web.openPayment(customer, quotedAgain(null), null).paymentUrl()).isNotBlank();
  }

  @Test
  void aSettledEarlierOrderNeedsNoSeparateConsent() {
    var unpaid = booking();
    reply(CREATE, error("BookingResult", "PAYMENT_NOT_COMPLETED", false, ids(unpaid)));
    var booked = quotedAgain(null);
    web.openPayment(customer, booked, null);
    web.paymentReturn(customer, booked);
    dispatcher.dispatch();
    reply(CREATE, ok("BookingResult", createdResult(booked)));
    assertThat(web.openPayment(customer, quotedAgain(null), null).paymentUrl()).isNotBlank();
  }

  /** The customer gave up an opened price for a new one, but its owner had taken the money. */
  private UUID paidEarlierOrder() {
    var first = openedPage();
    ask(nextKey(), "SQUAD-9", first);
    dispatcher.dispatch();
    reply(QUOTE, previousOrderPaid("QUOTE_MISMATCH", false));
    return first;
  }

  private static String previousOrderPaid(String code, boolean retryable) {
    return error("Quote", code, retryable, "{\"reason\":\"PREVIOUS_ORDER_PAID\"}");
  }

  @Test
  void aPaidEarlierOrderNeedsNoSeparateConsentForItsOwnersNextPrice() {
    var first = paidEarlierOrder();
    var third = quotedAgain(null);
    var restarted =
        new PartnerBookings(jdbc, tx, new CommerceRepository(jdbc), "http://localhost:3000");
    assertThat(restarted.openPayment(customer, third, null).paymentUrl()).isNotBlank();

    // The money is still with the owner, and the first order can neither book nor be refunded here.
    assertThat(order(first).paymentStatus()).isEqualTo("UNVERIFIED");
    assertThat(web.paymentReturn(customer, first).status()).isEqualTo("SUPERSEDED");
    dispatcher.dispatch();
    assertThat(requests(CREATE)).isEmpty();
    assertThat(jdbc.queryForObject("select count(*) from commerce_settlement", Integer.class))
        .isZero();
    funds(first, "FAILED", 1);
    assertThat(order(first).paymentStatus()).isEqualTo("REFUND_FAILED");
    assertThat(web.openPayment(customer, quotedAgain(third), null).paymentUrl()).isNotBlank();
  }

  @Test
  void aPaidEarlierOrderStillHoldsUpAnotherOwner() {
    var first = paidEarlierOrder();
    refused("PREVIOUS_ORDER_PAID", () -> ask(nextKey(), "SQUAD-4", first));
    var third = quotedAgain(null);
    // Its price comes from the other owner. This test can only produce prices of Squad 9.
    jdbc.update("update commerce_partner_order set squad_code='SQUAD-4' where id=?", third);
    refused("SEPARATE_STAY_UNCONFIRMED", () -> web.openPayment(customer, third, null));
    funds(first, "SUCCEEDED", 1);
    assertThat(web.openPayment(customer, third, null).paymentUrl()).isNotBlank();
  }

  @Test
  void anotherOpenPageStillNeedsConsentBesideAPaidEarlierOrder() {
    paidEarlierOrder();
    var third = quotedAgain(null);
    web.openPayment(customer, third, null);
    var fourth = quotedAgain(null);
    refused("SEPARATE_STAY_UNCONFIRMED", () -> web.openPayment(customer, fourth, null));
  }

  @ParameterizedTest
  @CsvSource({
    "BOOKING_UNAVAILABLE,true,PREVIOUS_SESSION_NOT_CLOSED",
    "NOT_ENOUGH_ROOMS,false,",
    "QUOTE_MISMATCH,false,"
  })
  void anyOtherRefusalLeavesTheEarlierPageOpen(String code, boolean retryable, String reason) {
    var first = openedPage();
    ask(nextKey(), "SQUAD-9", first);
    dispatcher.dispatch();
    var details = reason == null ? "null" : "{\"reason\":\"%s\"}".formatted(reason);
    reply(QUOTE, error("Quote", code, retryable, details));
    var third = quotedAgain(null);
    refused("SEPARATE_STAY_UNCONFIRMED", () -> web.openPayment(customer, third, null));
  }

  @Test
  void aRefusalOfAnUnrelatedPriceDoesNotProveThatTheEarlierOrderWasPaid() {
    openedPage();
    ask(nextKey(), "SQUAD-9", null);
    dispatcher.dispatch();
    reply(QUOTE, previousOrderPaid("QUOTE_MISMATCH", false));
    var third = quotedAgain(null);
    refused("SEPARATE_STAY_UNCONFIRMED", () -> web.openPayment(customer, third, null));
  }

  @Test
  void aMisboundOrContradictoryRefusalCannotReleaseTheEarlierPayment() {
    var first = openedPage();
    var second = ask(nextKey(), "SQUAD-9", first).orderId();
    dispatcher.dispatch();
    var paid = previousOrderPaid("QUOTE_MISMATCH", false);
    var contradictory = paid.replace("\"payload\":null", "\"payload\":" + quoteReply());
    var wrongKey = UUID.randomUUID().toString();
    assertThatThrownBy(() -> reply(QUOTE, paid, wrongKey))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> reply(QUOTE, ok("Quote", quoteReply()), wrongKey))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> reply(QUOTE, contradictory))
        .isInstanceOf(IllegalArgumentException.class);
    assertThat(order(second).status()).isEqualTo("QUOTE_PENDING");
    assertThat(order(second).failureCode()).isNull();
    assertThat(order(first).paymentStatus()).isEqualTo("UNVERIFIED");
    var third = quotedAgain(null);
    refused("SEPARATE_STAY_UNCONFIRMED", () -> web.openPayment(customer, third, null));
  }

  @Test
  void aContradictoryPaidRefusalIsSetAside() {
    var first = openedPage();
    var second = ask(nextKey(), "SQUAD-9", first).orderId();
    dispatcher.dispatch();
    var otherOrder =
        "{\"reason\":\"PREVIOUS_ORDER_PAID\",\"orderId\":\"%s\"}".formatted(UUID.randomUUID());
    for (var refusal :
        List.of(
            previousOrderPaid("QUOTE_MISMATCH", true),
            previousOrderPaid("BOOKING_UNAVAILABLE", true),
            previousOrderPaid("INVALID_REQUEST", false),
            error("Quote", "PREVIOUS_ORDER_PAID", false, "null"),
            error("Quote", "QUOTE_MISMATCH", false, otherOrder)))
      assertThatThrownBy(() -> reply(QUOTE, refusal)).isInstanceOf(IllegalArgumentException.class);
    assertThat(order(second).status()).isEqualTo("QUOTE_PENDING");
    assertThat(order(second).failureCode()).isNull();
  }

  @Test
  void aRefundThatFailsLaterClosesTheOtherOwnersPaymentPageAgain() {
    var first = openedPage();
    quoteExpired(181);
    bookings.closeExpiredQuotes();
    funds(first, "SUCCEEDED", 1);
    var second = quotedAgain(null);
    // The same as a switch to another owner, whose price this test cannot produce.
    jdbc.update(
        "update commerce_partner_order set squad_code='SQUAD-4',replaces_order_id=? where id=?",
        first,
        second);
    funds(first, "FAILED", 2);
    refused(
        "PREVIOUS_PAYMENT_OPEN",
        () -> web.openPayment(customer, second, new SeparateStay("SQUAD-4", 36000L, "USD")));
  }

  @Test
  void anUnpricedReplacementHidesNoPageFromTheSameOwnerEither() {
    var first = openedPage();
    var second = ask(nextKey(), "SQUAD-9", first).orderId();
    jdbc.update(
        "update commerce_partner_order set created_at=now()-interval '25 hours' where id=?",
        second);
    bookings.closeExpiredQuotes();
    refused("PREVIOUS_PAYMENT_OPEN", () -> ask(nextKey(), "SQUAD-9", second));
    funds(first, "SUCCEEDED", 1);
    assertThat(ask(nextKey(), "SQUAD-9", second).status()).isEqualTo("QUOTE_PENDING");
  }

  @Test
  void anUnpricedReplacementDoesNotHideTheFirstPaymentPage() {
    var first = openedPage();
    var second = ask(nextKey(), "SQUAD-9", first).orderId();
    jdbc.update(
        "update commerce_partner_order set created_at=now()-interval '25 hours' where id=?",
        second);
    bookings.closeExpiredQuotes();
    assertThat(order(second).status()).isEqualTo("EXPIRED");
    refused("PREVIOUS_PAYMENT_OPEN", () -> ask(nextKey(), "SQUAD-4", second));
  }

  @Test
  void openingThePageAndLeavingForAnotherOwnerAtTheSameMomentHaveOneWinner() throws Exception {
    var id = quoted();
    var opening = new CompletableFuture<Boolean>();
    var leaving = new CompletableFuture<Boolean>();
    tx.executeWithoutResult(
        ignored -> {
          jdbc.queryForList("select id from commerce_partner_order where id=? for update", id);
          opening.completeAsync(() -> succeeds(() -> web.openPayment(customer, id, null)));
          leaving.completeAsync(() -> succeeds(() -> ask(nextKey(), "SQUAD-4", id)));
          awaitBlocked(2);
        });
    boolean isOpened = opening.get(10, TimeUnit.SECONDS);
    assertThat(leaving.get(10, TimeUnit.SECONDS)).isEqualTo(!isOpened);
    assertThat(order(id).status()).isEqualTo(isOpened ? "QUOTED" : "SUPERSEDED");
  }

  private static boolean succeeds(Runnable step) {
    try {
      step.run();
      return true;
    } catch (CommerceError refused) {
      return false;
    }
  }

  @Test
  void aSecondReplacementWaitsUntilTheFirstIsRefusedForGood() {
    var first = quoted();
    ask(nextKey(), "SQUAD-9", first);
    refused("ORDER_CHANGED", () -> ask(nextKey(), "SQUAD-9", first));
    dispatcher.dispatch();
    reply(QUOTE, error("Quote", "NOT_ENOUGH_ROOMS", false, "null"));

    ask(nextKey(), "SQUAD-9", first);
    dispatcher.dispatch();
    reply(QUOTE, error("Quote", "QUOTE_MISMATCH", false, "{\"reason\":\"PREVIOUS_ORDER_PAID\"}"));
    assertThat(web.list(customer).getFirst().failureCode()).isEqualTo("PREVIOUS_ORDER_PAID");
    refused("PREVIOUS_ORDER_PAID", () -> ask(nextKey(), "SQUAD-9", first));
  }

  // --- decisions, cancellation and refunds ---

  @Test
  void theOwnersApprovalConfirmsTheStayOnce() {
    var id = created();
    var event = UUID.randomUUID();
    outcome(event, id, "BOOKING_CONFIRMED", "\"status\":\"CONFIRMED\",\"funds\":" + NO_REFUND);
    outcome(event, id, "BOOKING_CONFIRMED", "\"status\":\"CONFIRMED\",\"funds\":" + NO_REFUND);
    reply(CREATE, ok("BookingResult", createdResult(id)));
    assertThat(order(id).status()).isEqualTo("CONFIRMED");
    assertThat(
            jdbc.queryForObject(
                "select count(*) from commerce_inbox where source='pms'", Integer.class))
        .isEqualTo(1);
  }

  @Test
  void theCustomersReasonIsNeverShownAsTheHotels() {
    var id = created();
    web.cancel(customer, id, new Cancellation("Plans changed"));

    outcome(
        id,
        "BOOKING_CANCELLED",
        "\"status\":\"CANCELLED\",\"cancelledBy\":\"RECEPTIONIST\",\"version\":1,\"funds\":"
            + refund("PENDING", ""));

    assertThat(order(id).cancelledBy()).isEqualTo("RECEPTIONIST");
    assertThat(order(id).cancellationReason()).isNull();
  }

  @Test
  void anOlderMessageNeverReopensACancelledStay() {
    var id = booking();
    cancelled(id);
    reply(CREATE, ok("BookingResult", createdResult(id)));
    outcome(id, "BOOKING_CONFIRMED", "\"status\":\"CONFIRMED\"");
    outcome(id, "CREATE_RESOLVED", "\"result\":\"FAILED\",\"failureCode\":\"CANCELLED\"");

    var order = order(id);
    assertThat(order.status()).isEqualTo("CANCELLED");
    assertThat(order.cancelledBy()).isEqualTo("RECEPTIONIST");
    assertThat(order.cancellationReason()).isEqualTo("Flooded");
    assertThat(order.bookingId()).isEqualTo(reservation);
    assertThat(order.paymentStatus()).isEqualTo("REFUND_PENDING");
    everythingIsDue();
    dispatcher.dispatch();
    assertThat(requests(CREATE)).hasSize(1);
  }

  @Test
  void aCancellationKeepsItsFirstRequestTimeUntilTheOwnerAnswers() {
    var id = created();
    assertThat(web.cancel(customer, id, new Cancellation("Plans changed")).cancellation())
        .isEqualTo("REQUESTED");
    for (int tick = 0; tick < 5; tick++) {
      everythingIsDue();
      dispatcher.dispatch();
    }
    assertThat(requests(CANCEL)).hasSize(4);
    for (int click = 0; click < 3; click++) {
      assertThat(web.cancel(customer, id, new Cancellation("Asked again")).cancellation())
          .isEqualTo("REQUESTED");
      everythingIsDue();
      new PmsDispatcher(jdbc, tx, kafka).dispatch();
    }

    var bodies = requests(CANCEL).stream().map(this::body).toList();
    assertThat(bodies).extracting(b -> b.get("attempt").asInt()).containsExactly(1, 2, 3, 4);
    assertThat(bodies)
        .extracting(b -> b.get("correlationId"))
        .containsOnly(bodies.getFirst().get("correlationId"));
    assertThat(bodies)
        .extracting(b -> b.get("payload"))
        .containsOnly(bodies.getFirst().get("payload"));
    assertThat(bodies.getFirst().get("type").asString()).isEqualTo("CancellationRequest");
    var payload = bodies.getFirst().get("payload");
    assertThat(payload.get("orderId").asString()).isEqualTo(id.toString());
    assertThat(payload.get("pmsBookingId").asString()).isEqualTo("pms-1");
    assertThat(payload.get("bookingId").asString()).isEqualTo(reservation.toString());
    assertThat(payload.get("reason").asString()).isEqualTo("Plans changed");
    assertThat(Instant.parse(payload.get("requestedAt").asString()))
        .isBefore(Instant.now().plusSeconds(1));

    reply(
        CANCEL,
        ok(
            "CancellationResult",
            "{\"result\":\"CANCELLED\",\"orderId\":\"%s\",\"pmsBookingId\":\"pms-1\",\"booking\":null,\"funds\":%s}"
                .formatted(id, refund("PENDING", ",\"version\":1"))));
    assertThat(order(id).status()).isEqualTo("CANCELLED");
    assertThat(order(id).cancelledBy()).isEqualTo("CUSTOMER");
    assertThat(order(id).paymentStatus()).isEqualTo("REFUND_PENDING");
    assertThat(web.cancel(customer, id, null).status()).isEqualTo("CANCELLED");
  }

  @Test
  void anUnansweredBookingCanBeCancelledByItsOrder() {
    var id = booking();
    web.cancel(customer, id, null);
    dispatcher.dispatch();
    var payload = body(requests(CANCEL).getFirst()).get("payload");
    assertThat(payload.has("pmsBookingId")).isFalse();
    assertThat(payload.has("bookingId")).isFalse();
    assertThat(payload.has("reason")).isFalse();

    reply(CANCEL, ok("CancellationResult", unknown(id)));
    everythingIsDue();
    dispatcher.dispatch();
    web.cancel(customer, id, null);
    everythingIsDue();
    dispatcher.dispatch();
    assertThat(requests(CANCEL)).hasSize(1);
    assertThat(order(id).cancellation()).isEqualTo("REQUESTED");
    assertThat(order(id).status()).isEqualTo("OUTCOME_UNKNOWN");
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void aRefusedCancellationKeepsTheStay(boolean asOutcome) {
    var id = created();
    outcome(id, "BOOKING_CONFIRMED", "\"status\":\"CONFIRMED\"");
    web.cancel(customer, id, null);
    dispatcher.dispatch();
    if (asOutcome)
      outcome(
          id,
          "CANCELLATION_REFUSED",
          "\"failureCode\":\"CANCELLATION_NOT_ALLOWED\",\"denyReason\":\"PAST_CHECKIN\"");
    else
      reply(
          CANCEL,
          error(
              "CancellationResult",
              "CANCELLATION_NOT_ALLOWED",
              false,
              "{\"denyReason\":\"PAST_CHECKIN\",\"orderId\":\"%s\",\"pmsBookingId\":\"pms-1\"}"
                  .formatted(id)));

    var order = order(id);
    assertThat(order.status()).isEqualTo("CONFIRMED");
    assertThat(order.cancellation()).isEqualTo("REFUSED");
    assertThat(order.cancellationRefusal()).isEqualTo("CANCELLATION_NOT_ALLOWED");
    assertThat(order.denyReason()).isEqualTo("PAST_CHECKIN");
    refused("CANCELLATION_NOT_ALLOWED", () -> web.cancel(customer, id, null));
  }

  @Test
  void aCancellationThatOvertookTheCreateCanBeAskedAgain() {
    var id = booking();
    web.cancel(customer, id, null);
    dispatcher.dispatch();
    var first = body(requests(CANCEL).getFirst()).get("correlationId");
    var requestedAt = body(requests(CANCEL).getFirst()).get("payload").get("requestedAt");
    reply(
        CANCEL,
        error(
            "CancellationResult",
            "BOOKING_NOT_FOUND",
            false,
            "{\"orderId\":\"%s\"}".formatted(id)));
    assertThat(order(id).cancellation()).isNull();
    assertThat(order(id).cancellationRefusal()).isEqualTo("BOOKING_NOT_FOUND");

    web.cancel(customer, id, null);
    dispatcher.dispatch();
    assertThat(order(id).cancellation()).isEqualTo("REQUESTED");
    assertThat(body(requests(CANCEL).getLast()).get("correlationId")).isNotEqualTo(first);
    assertThat(body(requests(CANCEL).getLast()).get("payload").get("requestedAt"))
        .isEqualTo(requestedAt);
  }

  @Test
  void aPriceNobodyWaitsForIsClosedAfterADay() {
    var id = asked();
    jdbc.update("update commerce_partner_order set created_at=now()-interval '25 hours'");
    bookings.closeExpiredQuotes();
    dispatcher.dispatch();
    assertThat(order(id).status()).isEqualTo("EXPIRED");
    assertThat(stored()).doesNotContain("Linh");
    assertThat(sent).isEmpty();
  }

  @ParameterizedTest
  @ValueSource(ints = {-900, 1, 181})
  void anOpenedPaymentCanBeCancelledBeforeAnyCreate(int secondsPastExpiry) {
    var id = openedPage();
    quoteExpired(secondsPastExpiry);
    assertThat(web.cancel(customer, id, null).cancellation()).isEqualTo("REQUESTED");
    // The customer returns, the recovery job runs and Commerce restarts.
    web.paymentReturn(customer, id);
    bookings.closeExpiredQuotes();
    new PmsDispatcher(jdbc, tx, kafka).dispatch();

    assertThat(requests(CREATE)).isEmpty();
    var payload = body(requests(CANCEL).getFirst()).get("payload");
    assertThat(payload.get("orderId").asString()).isEqualTo(id.toString());
    assertThat(payload.has("pmsBookingId")).isFalse();
    assertThat(stored()).doesNotContain("Linh");
    reply(CANCEL, ok("CancellationResult", cancelledResult(id)));
    assertThat(order(id).status()).isEqualTo("CANCELLED");

    // The payment arrived late. Its owner refunds it once and repeats the news.
    funds(id, "PENDING", 1);
    funds(id, "SUCCEEDED", 2);
    funds(id, "SUCCEEDED", 2);
    assertThat(order(id).status()).isEqualTo("CANCELLED");
    assertThat(order(id).paymentStatus()).isEqualTo("REFUNDED");
    assertThat(order(id).refundAmountMinor()).isEqualTo(36000);
    assertThat(requests(CREATE)).isEmpty();
  }

  @Test
  void aCustomerWhoPaidTooLateCanStillCancelTheExpiredOrder() {
    var id = openedPage();
    quoteExpired(181);
    bookings.closeExpiredQuotes();
    assertThat(web.cancel(customer, id, null).cancellation()).isEqualTo("REQUESTED");
    dispatcher.dispatch();
    reply(CANCEL, ok("CancellationResult", cancelledResult(id)));
    assertThat(order(id).status()).isEqualTo("CANCELLED");
  }

  @Test
  void cancellingWhileTheCreateStillWaitsSendsOnlyTheCancellation() {
    var id = openedPage();
    web.paymentReturn(customer, id);
    web.cancel(customer, id, new Cancellation("Plans changed"));
    var requestedAt = payloadOf("CANCEL").get("requestedAt");
    // An outage outlasts the create window.
    brokerRefuses();
    dispatcher.dispatch();
    quoteExpired(300);
    brokerAccepts();
    everythingIsDue();
    new PmsDispatcher(jdbc, tx, kafka).dispatch();

    assertThat(requests(CREATE)).isEmpty();
    assertThat(body(requests(CANCEL).getFirst()).get("payload").get("requestedAt"))
        .isEqualTo(requestedAt);
    assertThat(order(id).status()).isEqualTo("OUTCOME_UNKNOWN");
    assertThat(order(id).cancellation()).isEqualTo("REQUESTED");
    assertThat(stored()).doesNotContain("Linh");
  }

  @Test
  void aCancellationWaitsForACreateThatMayBeOnItsWay() {
    var id = openedPage();
    web.paymentReturn(customer, id);
    brokerRefuses();
    dispatcher.dispatch();
    web.cancel(customer, id, null);
    brokerAccepts();
    dispatcher.dispatch();
    assertThat(requests(CANCEL)).isEmpty();

    var correlationId =
        jdbc.queryForObject(
            "select correlation_id::text from commerce_partner_command where kind='CREATE'",
            String.class);
    everythingIsDue();
    dispatcher.dispatch();
    dispatcher.dispatch();
    assertThat(body(requests(CREATE).getFirst()).get("correlationId").asString())
        .isEqualTo(correlationId);
    assertThat(sent.indexOf(requests(CREATE).getFirst()))
        .isLessThan(sent.indexOf(requests(CANCEL).getFirst()));
  }

  @Test
  void aBookingThePmsNeverSawNeedsNoOrderIdInItsRefusal() {
    var id = booking();
    web.cancel(customer, id, null);
    dispatcher.dispatch();
    assertThatThrownBy(
            () ->
                reply(
                    CANCEL,
                    error(
                        "CancellationResult",
                        "BOOKING_NOT_FOUND",
                        false,
                        "{\"orderId\":\"11111111-1111-4111-8111-111111111111\"}")))
        .isInstanceOf(IllegalArgumentException.class);
    assertThat(order(id).cancellation()).isEqualTo("REQUESTED");

    reply(CANCEL, error("CancellationResult", "BOOKING_NOT_FOUND", false, "null"));
    assertThat(order(id).cancellation()).isNull();
    assertThat(order(id).status()).isEqualTo("OUTCOME_UNKNOWN");
  }

  private JsonNode payloadOf(String kind) {
    return json.readTree(
        jdbc.queryForObject(
            "select payload::text from commerce_partner_command where kind=?", String.class, kind));
  }

  @Test
  void aRefusedCancellationOfAStayNobodyRequestedEndsTheOrder() {
    var id = openedPage();
    web.cancel(customer, id, null);
    dispatcher.dispatch();
    reply(
        CANCEL,
        error(
            "CancellationResult",
            "BOOKING_NOT_FOUND",
            false,
            "{\"orderId\":\"%s\"}".formatted(id)));
    // No create ever left Commerce, so no booking can exist. The payment is still the owner's.
    assertThat(order(id).status()).isEqualTo("NOT_BOOKED");
    assertThat(order(id).paymentStatus()).isEqualTo("UNVERIFIED");

    // The PMS repeats every final refusal as an outcome.
    outcome(id, "CANCELLATION_REFUSED", "\"failureCode\":\"INVALID_REQUEST\"");
    assertThat(order(id).status()).isEqualTo("NOT_BOOKED");
    assertThat(order(id).cancellation()).isNull();
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "CANCELLATION_NOT_ALLOWED|SOMETHING_NEW",
        "CANCELLATION_NOT_ALLOWED|BOOKING_IN_PROGRESS",
        "\"retryable\":false|\"retryable\":true",
        "\"pmsBookingId\":\"pms-1\"|\"pmsBookingId\":null",
        "\"orderId\"|\"otherId\""
      })
  void aCancellationRefusalOutsideTheAgreementKeepsTheRequest(String agreed, String broken) {
    var id = created();
    web.cancel(customer, id, null);
    dispatcher.dispatch();
    var refusal =
        error("CancellationResult", "CANCELLATION_NOT_ALLOWED", false, ids(id))
            .replace(agreed, broken);
    assertThatThrownBy(() -> reply(CANCEL, refusal)).isInstanceOf(IllegalArgumentException.class);
    assertThat(order(id).cancellation()).isEqualTo("REQUESTED");
  }

  @Test
  void anUnpaidQuoteHasNothingToCancel() {
    var id = quoted();
    refused("ORDER_CHANGED", () -> web.cancel(customer, id, null));
    refused("VALIDATION_FAILED", () -> web.cancel(customer, id, new Cancellation("x".repeat(501))));
  }

  @Test
  void onlyANewerRefundMessageChangesTheRefund() {
    var id = created();
    cancelled(id);
    funds(id, "SUCCEEDED", 2);
    assertThat(order(id).paymentStatus()).isEqualTo("REFUNDED");
    funds(id, "FAILED", 3);
    funds(id, "SUCCEEDED", 2);
    funds(id, "SUCCEEDED", 3); // The owner reused a version. The first one stays.
    assertThat(order(id).paymentStatus()).isEqualTo("REFUND_FAILED");
    assertThat(order(id).refundFailure()).isEqualTo("CARD_UNUSABLE");
    funds(id, "SUCCEEDED", 4);
    var order = order(id);
    assertThat(order.paymentStatus()).isEqualTo("REFUNDED");
    assertThat(order.refundAmountMinor()).isEqualTo(36000);
    assertThat(order.status()).isEqualTo("CANCELLED");
  }

  // --- messages that cannot be used ---

  @Test
  void anUnusableOutcomeChangesNothingAndCanBeSentAgain() {
    var id = created();
    var event = UUID.randomUUID();
    assertThatThrownBy(
            () ->
                outcome(
                    event,
                    id,
                    "BOOKING_CANCELLED",
                    "\"status\":\"CANCELLED\",\"cancelledBy\":\"CUSTOMER\",\"funds\":"
                        + refund("PENDING", "")))
        .isInstanceOf(IllegalArgumentException.class);
    assertThat(order(id).status()).isEqualTo("PENDING_APPROVAL");

    outcome(
        event,
        id,
        "BOOKING_CANCELLED",
        "\"status\":\"CANCELLED\",\"cancelledBy\":\"CUSTOMER\",\"version\":1,\"funds\":"
            + refund("PENDING", ""));
    assertThat(order(id).status()).isEqualTo("CANCELLED");
  }

  @Test
  void anOutcomeThatContradictsTheOrderIsSetAside() {
    var id = created();
    var unpaid = asked();
    for (Runnable contradiction :
        List.<Runnable>of(
            () -> outcome(UUID.randomUUID(), "BOOKING_CONFIRMED", "\"status\":\"CONFIRMED\""),
            () -> outcome(unpaid, "BOOKING_CONFIRMED", "\"status\":\"CONFIRMED\""),
            () -> outcome(id, "BOOKING_CONFIRMED", "\"pmsBookingId\":\"pms-2\""),
            () ->
                outcome(
                    id, "BOOKING_CONFIRMED", "\"bookingId\":\"%s\"".formatted(UUID.randomUUID())),
            () -> outcome(id, "SOMETHING_NEW", "\"status\":\"CONFIRMED\""),
            () ->
                outcome(
                    id,
                    "FUNDS_UPDATED",
                    "\"version\":1,\"funds\":" + refund("PENDING", "").replace("360.00", "361.00")),
            () -> outcome(id, "FUNDS_UPDATED", "\"version\":1,\"funds\":" + refund("LOST", ""))))
      assertThatThrownBy(contradiction::run).isInstanceOf(IllegalArgumentException.class);
    assertThat(order(id).status()).isEqualTo("PENDING_APPROVAL");
    assertThat(order(id).paymentStatus()).isEqualTo("PAID");
  }

  @Test
  void onlyAMessageForThisSquadInTheAgreedFormatIsRead() {
    var id = booking();
    var good = ok("BookingResult", createdResult(id));
    for (var bad :
        List.of(
            good.replace("\"squadCode\":\"SQUAD-10\"", "\"squadCode\":\"SQUAD-9\""),
            good.replace("\"version\":1", "\"version\":2"),
            good.replace("\"source\":\"PMS\"", "\"source\":\"CP\""),
            good.replace("BookingResult", "Quote"),
            good.replace("\"status\":\"OK\"", "\"status\":\"MAYBE\""),
            good.replace("\"orderId\":\"" + id, "\"orderId\":\"" + UUID.randomUUID()),
            good.replace("\"CREATED\"", "\"FAILED\"")))
      assertThatThrownBy(() -> reply(CREATE, bad)).isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> receive("pms.booking.create.response", "null"))
        .isInstanceOf(IllegalArgumentException.class);
    receive(
        "pms.booking.create.response", good.replace("CORRELATION", UUID.randomUUID().toString()));
    assertThat(order(id).status()).isEqualTo("OUTCOME_UNKNOWN");
  }
}
