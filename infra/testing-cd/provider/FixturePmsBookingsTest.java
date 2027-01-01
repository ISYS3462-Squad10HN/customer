package io.roomscanner.customer.discovery.fixtures;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.JsonNode;

/** The stand-in follows PMS Parts 2 and 4: PMS-API-06 to PMS-API-09. */
class FixturePmsBookingsTest extends FixturePmsScenario {
  private static final Duration DECIDED = Duration.ofSeconds(20);

  /** Commerce asks again after this long without an answer. */
  private static final Duration COMMERCE_WAIT = Duration.ofSeconds(10);

  private static Stream<FixturePmsCase> priceRefusals() {
    return Stream.of(FixturePmsCase.values()).filter(choice -> choice.priceRefusal() != null);
  }

  private static Stream<FixturePmsCase> bookingRefusals() {
    return Stream.of(FixturePmsCase.values()).filter(choice -> choice.bookingRefusal() != null);
  }

  private static Stream<FixturePmsCase> cancelRefusals() {
    return Stream.of(FixturePmsCase.values()).filter(choice -> choice.cancelRefusal() != null);
  }

  private static void assertRefused(JsonNode reply, String code) {
    assertThat(reply.path("status").asString()).isEqualTo("ERROR");
    assertThat(reply.at("/error/code").asString()).isEqualTo(code);
    assertThat(reply.at("/error/retryable").asBoolean(true)).isFalse();
    assertThat(reply.path("payload").isNull()).isTrue();
  }

  @Test
  void aFrenchRoomRejectsTheWrongOwner() {
    var hotel = FixturePmsHotel.in(FixturePmsHotel.City.PARIS).findFirst().orElseThrow();
    var room = hotel.roomId(hotel.rooms().getFirst());
    var price =
        json(pms.answer(request("quote", quote().replace(FixturePmsBookings.ROOM_ID, room), 1)));
    assertRefused(price, "ROOM_NOT_FOUND");
  }

  @ParameterizedTest
  @CsvSource({"PARIS,SQUAD-4", "BERLIN,SQUAD-4", "HANOI,SQUAD-9", "BANGKOK,SQUAD-9"})
  void aSharedRoomKeepsItsOwnerAndSyntheticPaymentDomainThroughQuoteAndBooking(
      FixturePmsHotel.City market, String owner) {
    var hotel = FixturePmsHotel.in(market).findFirst().orElseThrow();
    var room = hotel.roomId(hotel.rooms().getFirst());
    var price =
        json(
            pms.answer(
                request(
                    "quote",
                    quote().replace(FixturePmsBookings.ROOM_ID, room).replace("SQUAD-9", owner),
                    1)));
    assertThat(price.path("status").asString()).isEqualTo("OK");
    assertThat(price.at("/payload/squadCode").asString()).isEqualTo(owner);
    assertThat(price.at("/payload/payment/mode").asString()).isEqualTo("OWNER_COLLECTED");
    var expectedPrefix =
        owner.equals("SQUAD-4")
            ? "https://checkout.stripe.com/c/pay/"
            : "https://www.sandbox.paypal.com/checkoutnow?token=";
    assertThat(price.at("/payload/paymentUrl").asString())
        .isEqualTo(expectedPrefix + "TEST-" + price.at("/payload/paymentSessionId").asString());
    var created =
        json(
            pms.answer(
                request(
                    "create",
                    create(price.path("payload"))
                        .replace(FixturePmsBookings.ROOM_ID, room)
                        .replace("SQUAD-9", owner),
                    1)));
    assertThat(created.path("status").asString()).isEqualTo("OK");
  }

  @Test
  void aPriceKeepsCommercesRules() {
    nights = 20;
    rooms = 4;
    var message = pms.answer(request("quote", quote(), 1));
    var reply = json(message);
    assertThat(message.topic()).isEqualTo("pms.booking.quote.response");
    assertThat(message.key()).isEqualTo(FixturePmsBookings.ROOM_ID);
    assertThat(reply.path("type").asString()).isEqualTo("Quote");
    assertThat(reply.path("squadCode").asString()).isEqualTo("SQUAD-10");
    var price = reply.path("payload");
    assertThat(price.path("squadCode").asString()).isEqualTo("SQUAD-9");
    assertThat(price.path("nights").asInt()).isEqualTo(20);
    assertThat(price.path("total")).isEqualTo(price.path("subtotal"));
    assertThat(new BigDecimal(price.at("/total/value").asString()))
        .isEqualByComparingTo(
            new BigDecimal(price.at("/pricePerNight/value").asString())
                .multiply(BigDecimal.valueOf(80)));
    assertThat(price.path("discount").isNull()).isTrue();
    assertThat(price.at("/payment/mode").asString()).isEqualTo("OWNER_COLLECTED");
    assertThat(price.path("paymentUrl").asString())
        .isEqualTo(
            "https://www.sandbox.paypal.com/checkoutnow?token=TEST-"
                + price.path("paymentSessionId").asString());
    assertThat(price.path("cancellationPolicy").asString()).isNotBlank();
    assertThat(Instant.parse(price.path("expiresAt").asString()))
        .isEqualTo(START.plus(Duration.ofMinutes(15)));
    later(Duration.ofSeconds(12));
    assertThat(price()).as("the same request again").isEqualTo(price);
  }

  @Test
  void aNormalStayIsBookedConfirmedCancelledAndRefunded() {
    var created = book();
    assertThat(created.path("type").asString()).isEqualTo("BookingResult");
    assertThat(created.at("/payload/result").asString()).isEqualTo("CREATED");
    assertThat(created.at("/payload/booking/status").asString()).isEqualTo("PENDING_APPROVAL");
    later(DECIDED);
    assertThat(outcomes())
        .extracting(FixturePmsScenario::line)
        .containsExactly("CREATE_RESOLVED CREATED", "BOOKING_CONFIRMED");

    var cancelled = ask("cancel", cancel());
    assertThat(cancelled.path("type").asString()).isEqualTo("CancellationResult");
    assertThat(cancelled.at("/payload/result").asString()).isEqualTo("CANCELLED");
    assertThat(cancelled.at("/payload/booking/bookingId"))
        .isEqualTo(created.at("/payload/booking/bookingId"));
    assertThat(cancelled.at("/payload/funds/status").asString()).isEqualTo("PENDING");
    assertThat(cancelled.at("/payload/funds/version").asInt()).isEqualTo(1);
    assertThat(story())
        .containsExactly("BOOKING_CANCELLED CUSTOMER PENDING v1", "FUNDS_UPDATED SUCCEEDED v2");
    assertThat(story()).as("each outcome once").isEmpty();
  }

  @Test
  void anOutcomeCarriesTheAgreedEnvelope() {
    book();
    later(DECIDED);
    var message = pms.due(now).getFirst();
    assertThat(message.topic()).isEqualTo("pms.booking.outcome");
    assertThat(message.key()).isEqualTo(order);
    var envelope = json(message);
    assertThat(envelope.path("type").asString()).isEqualTo("BookingOutcome");
    assertThat(envelope.has("status")).isFalse();
    assertThat(envelope.path("correlationId")).isEqualTo(envelope.at("/payload/outcomeId"));
    assertThat(envelope.at("/payload/pmsBookingId").asString()).isNotBlank();
    assertThat(envelope.at("/payload/squadCode").asString()).isEqualTo("SQUAD-9");
    assertThat(envelope.at("/payload/booking/orderId").asString()).isEqualTo(order);
  }

  @ParameterizedTest
  @MethodSource("priceRefusals")
  void everyPriceRefusalCanBeChosen(FixturePmsCase choice) {
    choose(choice);
    assertRefused(ask("quote", quote()), choice.priceRefusal());
  }

  @Test
  void aBusyHotelGivesItsPriceAtTheThirdTry() {
    choose(FixturePmsCase.PRICE_AT_THIRD_TRY);
    for (int attempt = 1; attempt <= 2; attempt++) {
      var busy = json(pms.answer(request("quote", quote(), attempt)));
      assertThat(busy.at("/error/code").asString()).isEqualTo("BOOKING_UNAVAILABLE");
      assertThat(busy.at("/error/retryable").asBoolean()).isTrue();
    }
    assertThat(json(pms.answer(request("quote", quote(), 3))).path("status").asString())
        .isEqualTo("OK");
    var other = new FixturePmsScenario();
    other.choose(FixturePmsCase.PRICE_UNAVAILABLE);
    var never = json(other.pms.answer(other.request("quote", other.quote(), 4)));
    assertThat(never.at("/error/code").asString()).isEqualTo("BOOKING_UNAVAILABLE");
  }

  @ParameterizedTest
  @CsvSource({
    "EARLIER_PAYMENT_OPEN,BOOKING_UNAVAILABLE,true,PREVIOUS_SESSION_NOT_CLOSED",
    "EARLIER_ORDER_PAID,QUOTE_MISMATCH,false,PREVIOUS_ORDER_PAID"
  })
  void aNewPriceCanMeetAnEarlierPayment(
      FixturePmsCase choice, String code, boolean isRetryable, String reason) {
    choose(choice);
    assertThat(price().has("quoteId")).as("without an earlier order").isTrue();

    var next = new FixturePmsScenario();
    next.choose(choice);
    next.replaces = order;
    var error = next.ask("quote", next.quote()).path("error");
    assertThat(error.path("code").asString()).isEqualTo(code);
    assertThat(error.path("retryable").asBoolean()).isEqualTo(isRetryable);
    assertThat(error.at("/details/reason").asString()).isEqualTo(reason);
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "8cc667ad-ddec-470a-98b5-a21a8eac2994|8cc667ad-ddec-470a-98b5-a21a8eac2990|ROOM_NOT_FOUND",
        "SQUAD-9|SQUAD-4|ROOM_NOT_FOUND",
        "\"checkOut\":\"2027-01-13\"|\"checkOut\":\"2027-01-12\"|INVALID_DATE_RANGE",
        "\"quantity\":1|\"quantity\":0|INVALID_QUANTITY",
        "\"quantity\":1|\"quantity\":99|NOT_ENOUGH_ROOMS",
        "\"adults\":4|\"adults\":0|INVALID_REQUEST"
      })
  void aWrongPriceRequestIsRefused(String valid, String wrong, String code) {
    assertRefused(ask("quote", quote().replace(valid, wrong)), code);
  }

  @Test
  void anotherRequestUnderTheSameOrderIsRefused() {
    price();
    nights = 20;
    assertRefused(ask("quote", quote()), "QUOTE_MISMATCH");
  }

  @ParameterizedTest
  @MethodSource("bookingRefusals")
  void everyBookingRefusalCanBeChosenAndReturnsTakenMoney(FixturePmsCase choice) {
    choose(choice);
    var code = choice.bookingRefusal();
    var refused = book();
    assertRefused(refused, code);
    assertThat(refused.at("/error/details/orderId").asString()).isEqualTo(order);
    assertThat(refused.at("/error/details/pmsBookingId").asString()).isNotBlank();
    boolean nothingTaken =
        List.of("PAYMENT_NOT_COMPLETED", "INVALID_REQUEST", "QUOTE_NOT_FOUND").contains(code);
    var ended = "CREATE_RESOLVED FAILED " + code;
    if (nothingTaken) assertThat(story()).containsExactly(ended);
    else
      assertThat(story())
          .containsExactly(ended, "FUNDS_UPDATED PENDING v1", "FUNDS_UPDATED SUCCEEDED v2");
  }

  @Test
  void aBookingRequestMustMatchItsPrice() {
    assertRefused(ask("create", create(FixturePmsMessages.JSON.readTree("{}"))), "QUOTE_NOT_FOUND");
    assertThat(story()).isEmpty();

    var changed = new FixturePmsScenario();
    var create = changed.create(changed.price()).replace("\"adults\":4", "\"adults\":3");
    assertRefused(changed.ask("create", create), "QUOTE_MISMATCH");
    assertThat(changed.story())
        .as("the payment of this order is returned")
        .containsExactly(
            "CREATE_RESOLVED FAILED QUOTE_MISMATCH",
            "FUNDS_UPDATED PENDING v1",
            "FUNDS_UPDATED SUCCEEDED v2");
  }

  /** PMS Part 4, section 4: a request with a wrong binding changes nothing, before or after. */
  @ParameterizedTest
  @ValueSource(strings = {"paymentSessionId", "quoteId"})
  void aRequestForAnotherOrdersPaymentChangesNothing(String field) {
    var price = price();
    var right = create(price);
    var wrong = right.replace(price.path(field).asString(), UUID.randomUUID().toString());

    assertRefused(ask("create", wrong), "QUOTE_MISMATCH");
    later(Duration.ofSeconds(1));
    var created = ask("create", right).path("payload");
    assertThat(created.path("result").asString()).as("a valid retry").isEqualTo("CREATED");
    later(Duration.ofSeconds(1));
    assertRefused(ask("create", wrong), "QUOTE_MISMATCH");
    assertThat(ask("create", right).path("payload")).as("the same again").isEqualTo(created);

    var story = List.of("CREATE_RESOLVED CREATED", "BOOKING_CONFIRMED");
    assertThat(story()).isEqualTo(story);
    restart();
    assertThat(story()).as("after a restart").isEqualTo(story);
  }

  @Test
  void aRefusedRequestDoesNotBlockAValidOne() {
    assertRefused(ask("cancel", cancel()), "BOOKING_NOT_FOUND");
    assertRefused(ask("quote", quote().replace("\"adults\":4", "\"adults\":0")), "INVALID_REQUEST");
    later(Duration.ofSeconds(1));
    assertThat(book().at("/payload/result").asString()).isEqualTo("CREATED");
    assertThat(story()).containsExactly("CREATE_RESOLVED CREATED", "BOOKING_CONFIRMED");
  }

  /** PMS Part 2, section 9. */
  @ParameterizedTest
  @EnumSource
  void anOutcomeNamesABookingOnlyWhenTheHotelMadeOne(FixturePmsCase choice) {
    for (boolean isCancelled : List.of(false, true)) {
      var stay = new FixturePmsScenario();
      stay.choose(choice);
      stay.book();
      stay.later(Duration.ofSeconds(5));
      if (isCancelled) stay.ask("cancel", stay.cancel());
      stay.later(LONG_AFTER);
      var outcomes = stay.outcomes();
      boolean wasBooked =
          outcomes.stream()
              .anyMatch(outcome -> "CREATED".equals(outcome.path("result").asString("")));
      assertThat(outcomes)
          .allSatisfy(
              outcome -> assertThat(outcome.path("bookingId").isNull()).isNotEqualTo(wasBooked));
    }
  }

  @Test
  void paymentAtTheExactExpiryIsInTime() {
    var price = price();
    now = Instant.parse(price.path("expiresAt").asString());
    assertThat(ask("create", create(price)).at("/payload/result").asString()).isEqualTo("CREATED");
    assertThat(story()).containsExactly("CREATE_RESOLVED CREATED", "BOOKING_CONFIRMED");
  }

  @Test
  void aLatePaymentIsRefusedAndRefundedInFull() {
    choose(FixturePmsCase.BOOKING_QUOTE_EXPIRED);
    var price = price();
    now = Instant.parse(price.path("expiresAt").asString()).plusMillis(1);
    assertRefused(ask("create", create(price)), "QUOTE_EXPIRED");
    later(LONG_AFTER);
    var events = outcomes();
    assertThat(events)
        .extracting(FixturePmsScenario::line)
        .containsExactly(
            "CREATE_RESOLVED FAILED QUOTE_EXPIRED",
            "FUNDS_UPDATED PENDING v1",
            "FUNDS_UPDATED SUCCEEDED v2");
    assertThat(events.getLast().at("/funds/amount")).isEqualTo(price.path("total"));
    assertThat(story()).isEmpty();
  }

  @Test
  void aCustomerWhoNeverCameBackHasNotPaid() {
    var price = price();
    later(Duration.ofMinutes(15).plusSeconds(20));
    assertRefused(ask("create", create(price)), "PAYMENT_NOT_COMPLETED");
    assertThat(story()).containsExactly("CREATE_RESOLVED FAILED PAYMENT_NOT_COMPLETED");
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "RESULT_UNKNOWN_THEN_BOOKED|CREATE_RESOLVED CREATED,BOOKING_CONFIRMED",
        "RESULT_UNKNOWN_THEN_REFUNDED|FUNDS_UPDATED PENDING v1,FUNDS_UPDATED SUCCEEDED v2,"
            + "CREATE_RESOLVED FAILED NOT_CREATED SUCCEEDED v2",
        "RESULT_NEVER_KNOWN|"
      })
  void anUnknownResultIsSettledByOutcomes(FixturePmsCase choice, String story) {
    choose(choice);
    var reply = book();
    assertThat(reply.path("status").asString()).isEqualTo("OK");
    assertThat(reply.at("/payload/result").asString()).isEqualTo("OUTCOME_UNKNOWN");
    assertThat(reply.at("/payload/booking").isNull()).isTrue();
    assertThat(String.join(",", story())).isEqualTo(story == null ? "" : story);
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "RESULT_LOST|CREATE_RESOLVED CREATED,BOOKING_CONFIRMED",
        "RESULT_UNKNOWN_THEN_TOO_LATE|CREATE_RESOLVED FAILED DEADLINE_EXPIRED,"
            + "FUNDS_UPDATED PENDING v1,FUNDS_UPDATED SUCCEEDED v2"
      })
  void aLostResultStillArrivesAsAnOutcome(FixturePmsCase choice, String story) {
    choose(choice);
    assertThat(delays("create", create(price()))).isEmpty();
    assertThat(String.join(",", story())).isEqualTo(story);
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "HOTEL_NEVER_DECIDES|CREATE_RESOLVED CREATED",
        "HOTEL_DECLINES|CREATE_RESOLVED CREATED,BOOKING_CANCELLED RECEPTIONIST PENDING v1,"
            + "FUNDS_UPDATED SUCCEEDED v2",
        "HOTEL_CANCELS|CREATE_RESOLVED CREATED,BOOKING_CONFIRMED,"
            + "BOOKING_CANCELLED RECEPTIONIST PENDING v1,FUNDS_UPDATED SUCCEEDED v2",
        "NEWEST_FIRST|FUNDS_UPDATED SUCCEEDED v2,BOOKING_CANCELLED RECEPTIONIST PENDING v1,"
            + "BOOKING_CONFIRMED,CREATE_RESOLVED CREATED"
      })
  void theHotelDecidesByCase(FixturePmsCase choice, String story) {
    choose(choice);
    book();
    assertThat(String.join(",", story())).isEqualTo(story);
  }

  @Test
  void unorderedOutcomesWaitUntilTheNewestExists() {
    choose(FixturePmsCase.NEWEST_FIRST);
    book();
    later(DECIDED);
    assertThat(outcomes()).isEmpty();
  }

  @Test
  void aHotelsCancellationStaysTheResult() {
    choose(FixturePmsCase.HOTEL_DECLINES);
    book();
    story();
    var reply = ask("cancel", cancel());
    assertThat(reply.at("/payload/result").asString()).isEqualTo("CANCELLED");
    assertThat(reply.at("/payload/booking/cancelledBy").asString()).isEqualTo("RECEPTIONIST");
    assertThat(story()).isEmpty();
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "REFUND_FAILS|BOOKING_CANCELLED CUSTOMER PENDING v1,FUNDS_UPDATED FAILED v2",
        "REFUND_FAILS_THEN_RETURNED|BOOKING_CANCELLED CUSTOMER PENDING v1,"
            + "FUNDS_UPDATED FAILED v2,FUNDS_UPDATED SUCCEEDED v3",
        "REFUND_RETURNED_THEN_FAILS|BOOKING_CANCELLED CUSTOMER PENDING v1,"
            + "FUNDS_UPDATED SUCCEEDED v2,FUNDS_UPDATED FAILED v3",
        "CANCEL_WITHOUT_REFUND|BOOKING_CANCELLED CUSTOMER"
      })
  void aCancelledStayCanHaveEveryRefundResult(FixturePmsCase choice, String story) {
    choose(choice);
    book();
    later(DECIDED);
    outcomes();
    var reply = ask("cancel", cancel());
    assertThat(reply.at("/payload/funds/movement").asString())
        .isEqualTo(choice == FixturePmsCase.CANCEL_WITHOUT_REFUND ? "NONE" : "OWNER_REFUND");
    assertThat(String.join(",", story())).isEqualTo(story);
  }

  @ParameterizedTest
  @MethodSource("cancelRefusals")
  void everyCancellationRefusalCanBeChosen(FixturePmsCase choice) {
    choose(choice);
    book();
    later(DECIDED);
    outcomes();
    var reply = ask("cancel", cancel());
    if (choice == FixturePmsCase.CANCEL_UNKNOWN_THEN_REFUSED)
      assertThat(reply.at("/payload/result").asString()).isEqualTo("OUTCOME_UNKNOWN");
    else {
      assertRefused(reply, choice.cancelRefusal());
      assertThat(reply.at("/error/details/denyReason").asString(null))
          .isEqualTo(choice.denyReason());
    }
    later(LONG_AFTER);
    assertThat(outcomes())
        .singleElement()
        .satisfies(
            refused -> {
              assertThat(line(refused)).isEqualTo("CANCELLATION_REFUSED " + choice.cancelRefusal());
              assertThat(refused.path("denyReason").asString(null)).isEqualTo(choice.denyReason());
            });
  }

  @Test
  void aConfirmedStayCannotBeCancelledFromItsFirstDay() {
    book();
    now = Instant.parse("2027-01-12T07:00:00Z");
    outcomes();
    assertRefused(ask("cancel", cancel()), "CANCELLATION_NOT_ALLOWED");
  }

  @Test
  void anUnknownCancellationEndsWithAnOutcome() {
    choose(FixturePmsCase.CANCEL_UNKNOWN_THEN_DONE);
    book();
    later(DECIDED);
    outcomes();
    assertThat(ask("cancel", cancel()).at("/payload/result").asString())
        .isEqualTo("OUTCOME_UNKNOWN");
    later(Duration.ofSeconds(5));
    assertThat(outcomes()).isEmpty();
    assertThat(story())
        .containsExactly("BOOKING_CANCELLED CUSTOMER PENDING v1", "FUNDS_UPDATED SUCCEEDED v2");
  }

  @Test
  void aCancellationBeforeTheBookingRequestPreventsTheBooking() {
    var price = price();
    var cancelled = ask("cancel", cancel());
    assertThat(cancelled.at("/payload/result").asString()).isEqualTo("CANCELLED");
    assertThat(cancelled.at("/payload/booking").isNull()).isTrue();
    assertThat(cancelled.at("/payload/funds/movement").asString()).isEqualTo("NONE");
    later(Duration.ofSeconds(1));
    assertThat(ask("create", create(price)).at("/payload/result").asString())
        .isEqualTo("OUTCOME_UNKNOWN");
    assertThat(story())
        .containsExactly("BOOKING_CANCELLED CUSTOMER", "CREATE_RESOLVED FAILED CANCELLED");
  }

  @Test
  void aCancellationSettlesAnUnknownResult() {
    choose(FixturePmsCase.RESULT_NEVER_KNOWN);
    book();
    later(DECIDED);
    assertThat(ask("cancel", cancel()).at("/payload/booking/status").asString())
        .isEqualTo("CANCELLED");
    assertThat(story())
        .containsExactly(
            "CREATE_RESOLVED CREATED",
            "BOOKING_CANCELLED CUSTOMER PENDING v1",
            "FUNDS_UPDATED SUCCEEDED v2");

    var unbooked = new FixturePmsScenario();
    unbooked.choose(FixturePmsCase.RESULT_UNKNOWN_THEN_REFUNDED);
    unbooked.book();
    unbooked.later(Duration.ofSeconds(5));
    assertThat(unbooked.ask("cancel", unbooked.cancel()).at("/payload/booking").isNull()).isTrue();
    assertThat(unbooked.story())
        .containsExactly(
            "CREATE_RESOLVED FAILED CANCELLED",
            "BOOKING_CANCELLED CUSTOMER",
            "FUNDS_UPDATED PENDING v1",
            "FUNDS_UPDATED SUCCEEDED v2");
  }

  @Test
  void aCancellationWithoutAPriceIsNotFound() {
    assertRefused(ask("cancel", cancel()), "BOOKING_NOT_FOUND");
    assertThat(story()).isEmpty();
  }

  @Test
  void aCancellationAfterAFailedBookingIsRefused() {
    choose(FixturePmsCase.BOOKING_NOT_PAID);
    book();
    later(DECIDED);
    assertRefused(ask("cancel", cancel()), "INVALID_REQUEST");
  }

  @Test
  void answersCanBeLateLostOrRepeated() {
    assertThat(delays("quote", quote())).containsExactly(Duration.ZERO);

    var late = new FixturePmsScenario();
    late.choose(FixturePmsCase.LATE_PRICE);
    assertThat(late.delays("quote", late.quote()))
        .singleElement()
        .satisfies(delay -> assertThat(delay).isGreaterThan(COMMERCE_WAIT));

    var silent = new FixturePmsScenario();
    silent.choose(FixturePmsCase.NO_PRICE);
    assertThat(silent.delays("quote", silent.quote())).isEmpty();

    var twice = new FixturePmsScenario();
    twice.choose(FixturePmsCase.SENT_TWICE);
    assertThat(twice.delays("quote", twice.quote())).containsExactly(Duration.ZERO, Duration.ZERO);
    assertThat(twice.delays("create", twice.create(twice.price()))).hasSize(2);
    assertThat(twice.story())
        .containsExactly(
            "CREATE_RESOLVED CREATED",
            "CREATE_RESOLVED CREATED",
            "BOOKING_CONFIRMED",
            "BOOKING_CONFIRMED");

    var slow = new FixturePmsScenario();
    slow.choose(FixturePmsCase.RESULT_AFTER_CONFIRMATION);
    assertThat(slow.delays("create", slow.create(slow.price())))
        .singleElement()
        .satisfies(delay -> assertThat(delay).isGreaterThan(DECIDED));

    var lost = new FixturePmsScenario();
    lost.choose(FixturePmsCase.CANCEL_LOST);
    lost.book();
    assertThat(lost.delays("cancel", lost.cancel())).isEmpty();
    assertThat(lost.story()).contains("BOOKING_CANCELLED CUSTOMER PENDING v1");
  }

  @ParameterizedTest
  @EnumSource
  void aRestartRepeatsTheSameOutcomes(FixturePmsCase choice) {
    choose(choice);
    var price = price();
    pms.answer(request("create", create(price), 1));
    later(DECIDED);
    pms.answer(request("cancel", cancel(), 1));
    later(LONG_AFTER);
    var before = pms.due(now).stream().map(FixturePmsBookingsTest::content).toList();
    restart();
    assertThat(pms.due(now).stream().map(FixturePmsBookingsTest::content)).isEqualTo(before);
  }

  private static JsonNode content(ProducerRecord<String, byte[]> message) {
    return json(message).path("payload");
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "\"version\":1|\"version\":2",
        "\"source\":\"CP\"|\"source\":\"PP\"",
        "pms.booking.quote.response|pms.booking.outcome",
        "\"orderId\"|\"order\"",
        "\"quantity\":1|\"quantity\":\"many\""
      })
  void otherMessagesAreIgnored(String valid, String other) {
    var request = request("quote", quote(), 1);
    assertThat(pms.answer(request)).isNotNull();
    var text = new String(request.value(), UTF_8).replace(valid, other);
    var changed = new ConsumerRecord<>(request.topic(), 0, 9, request.key(), text.getBytes(UTF_8));
    assertThat(pms.answer(changed)).isNull();
    assertThat(pms.answer(new ConsumerRecord<>(request.topic(), 0, 10, "x", null))).isNull();
  }
}
