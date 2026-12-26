package io.roomscanner.customer.discovery.fixtures;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.List;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import tools.jackson.databind.JsonNode;

/** Testers choose a hotel to see what lost, late and repeated booking messages do. */
class FixtureBookingDeliveryTest extends FixtureBookingScenario {
  // How long Commerce waits for a price.
  private static final Duration QUOTE_WAIT = Duration.ofMillis(8_500);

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

  private List<Duration> quoteDelays(Choice choice) {
    return delays("booking-quote", "{" + stay(choice) + "}");
  }

  private List<Duration> createDelays(Choice choice, JsonNode quote) {
    return delays("booking-create", create(choice, quote, payment(quote)));
  }

  private List<Duration> delays(String exchange, String body) {
    return bookings.sendAfter(bookings.answer(request(exchange, body)));
  }
}
