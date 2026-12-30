package io.roomscanner.customer.discovery.fixtures;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import tools.jackson.databind.JsonNode;

/** Testers choose a hotel to see what lost, late and repeated booking messages do. */
class FixtureBookingDeliveryTest extends FixtureBookingScenario {
  // How long Commerce waits for a price.
  private static final Duration QUOTE_WAIT = Duration.ofMillis(8_500);

  // How long Commerce waits for a status before it sends the command again.
  private static final Duration STATUS_WAIT = Duration.ofSeconds(2);

  // The hotel has confirmed by now but has not cancelled yet.
  private static final Duration CONFIRMED_ONLY = Duration.ofSeconds(20);

  @ParameterizedTest
  @CsvSource({"JP-TYO,Tokyo Bay Hotel", "KR-SEL,Garden Hotel"})
  void anOrdinaryHotelAnswersEachRequestOnceAtOnce(String market, String hotel) {
    var choice = room(market, hotel);
    var quote = ask("booking-quote", "{" + stay(choice) + "}");
    assertThat(quoteDelays(choice)).containsExactly(Duration.ZERO);
    assertThat(createDelays(choice, quote)).containsExactly(Duration.ZERO);
    assertThat(delays("booking-status", statusRequest())).containsExactly(Duration.ZERO);
    later(LONG_AFTER);
    assertThat(outcomes()).hasSize(1);
  }

  @ParameterizedTest
  @CsvSource({"JP-TYO,Kiri Guesthouse", "KR-SEL,Nuri Guesthouse"})
  void theQuoteComesTooLate(String market, String hotel) {
    assertThat(quoteDelays(room(market, hotel)))
        .singleElement()
        .satisfies(delay -> assertThat(delay).isGreaterThan(QUOTE_WAIT));
  }

  @ParameterizedTest
  @CsvSource({"JP-TYO,Sora Inn", "KR-SEL,Boram Inn"})
  void lostRepliesCanStillBeRecovered(String market, String hotel) {
    var choice = room(market, hotel);
    assertThat(quoteDelays(choice)).containsExactly(Duration.ZERO);
    var quote = ask("booking-quote", "{" + stay(choice) + "}");
    assertThat(createDelays(choice, quote)).isEmpty();
    assertThat(status().path("reservation").path("bookingStatus").asString())
        .isEqualTo("PENDING_APPROVAL");
    assertThat(delays("booking-status", statusRequest())).containsExactly(Duration.ZERO);

    assertThat(delays("booking-cancel", cancel(null, "cus-1", payment(quote)))).isEmpty();
    assertThat(outcomes())
        .singleElement()
        .satisfies(
            outcome ->
                assertThat(outcome.path("bookingStatus").asString())
                    .isEqualTo("CANCELLED_BY_CUSTOMER"));
  }

  @ParameterizedTest
  @CsvSource({"JP-TYO,Kumo House", "KR-SEL,Dalsoop House"})
  void everyMessageIsSentTwice(String market, String hotel) {
    var choice = room(market, hotel);
    var quote = ask("booking-quote", "{" + stay(choice) + "}");
    assertThat(quoteDelays(choice)).containsExactly(Duration.ZERO, Duration.ZERO);
    assertThat(createDelays(choice, quote)).containsExactly(Duration.ZERO, Duration.ZERO);
    later(LONG_AFTER);
    var messages = bookings.due(now);
    assertThat(messages).hasSize(2);
    assertThat(messages.get(1))
        .as("the same event, not a second decision")
        .isEqualTo(messages.get(0));
  }

  @ParameterizedTest
  @CsvSource({"JP-TYO,Hikari Suites", "KR-SEL,Haneul Suites"})
  void theHotelNeverDecidesUntilTheCustomerCancels(String market, String hotel) {
    var bookingId = book(room(market, hotel)).path("bookingId").asString();
    later(Duration.ofDays(2));
    assertThat(outcomes()).isEmpty();
    assertThat(status().path("reservation").path("bookingStatus").asString())
        .isEqualTo("PENDING_APPROVAL");

    var answer = ask("booking-cancel", cancel(bookingId, "cus-1", null));
    assertThat(answer.path("decision").asString()).isEqualTo("ACCEPTED");
    assertThat(outcomes())
        .singleElement()
        .satisfies(
            outcome ->
                assertThat(outcome.path("paymentDecision").path("action").asString())
                    .isEqualTo("REFUND"));
  }

  @ParameterizedTest
  @CsvSource({"JP-TYO,Tsubaki Villa", "KR-SEL,Haebit Villa"})
  void afterThreeNightsTheNewestDecisionArrivesFirst(String market, String hotel) {
    departure = ARRIVAL.plusDays(3);
    book(room(market, hotel));
    later(CONFIRMED_ONLY);
    assertThat(outcomes()).as("the confirmation is held back").isEmpty();
    assertThat(status().path("reservation").path("bookingStatus").asString())
        .isEqualTo("CONFIRMED");

    later(LONG_AFTER);
    assertThat(outcomes())
        .extracting(
            outcome -> outcome.path("revision").asInt(),
            outcome -> outcome.path("bookingStatus").asString())
        .containsExactly(tuple(3, "CANCELLED_BY_PROVIDER"), tuple(2, "CONFIRMED"));
    assertThat(outcomes()).as("each decision is sent once").isEmpty();
  }

  @Test
  void aCustomersCancellationAlsoArrivesBeforeTheOlderConfirmation() {
    departure = ARRIVAL.plusDays(3);
    var bookingId = book(BAY).path("bookingId").asString();
    later(CONFIRMED_ONLY);
    ask("booking-cancel", cancel(bookingId, "cus-1", null));
    assertThat(outcomes())
        .extracting(outcome -> outcome.path("bookingStatus").asString())
        .containsExactly("CANCELLED_BY_CUSTOMER", "CONFIRMED");
  }

  @ParameterizedTest
  @CsvSource({"JP-TYO,Tokyo Bay Hotel", "KR-SEL,Garden Hotel"})
  void forFourNightsRepliesArriveAfterTheDecision(String market, String hotel) {
    departure = ARRIVAL.plusDays(4);
    var choice = room(market, hotel);
    assertThat(quoteDelays(choice)).containsExactly(Duration.ZERO);
    var quote = ask("booking-quote", "{" + stay(choice) + "}");
    assertThat(createDelays(choice, quote))
        .singleElement()
        .satisfies(delay -> assertThat(delay).isGreaterThan(CONFIRMED_ONLY));
    assertThat(delays("booking-status", statusRequest()))
        .singleElement()
        .satisfies(delay -> assertThat(delay).isGreaterThan(STATUS_WAIT));

    later(CONFIRMED_ONLY);
    assertThat(outcomes()).hasSize(1);
    assertThat(delays("booking-cancel", cancel(null, "cus-1", payment(quote))))
        .singleElement()
        .satisfies(delay -> assertThat(delay).isGreaterThan(STATUS_WAIT));
  }

  private List<Duration> quoteDelays(Choice choice) {
    return delays("booking-quote", "{" + stay(choice) + "}");
  }

  private List<Duration> createDelays(Choice choice, JsonNode quote) {
    return delays("booking-create", create(choice, quote, payment(quote)));
  }

  private List<Duration> delays(String exchange, String body) {
    var request = request(exchange, body);
    bookings.answer(request);
    return bookings.sendAfter(request);
  }
}
