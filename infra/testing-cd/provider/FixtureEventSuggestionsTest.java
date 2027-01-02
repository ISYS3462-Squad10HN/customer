package io.roomscanner.customer.discovery.fixtures;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The stand-in suggests hotels for a saved event, as the CP–PP contract describes. */
class FixtureEventSuggestionsTest {
  private static final String REQUEST = "rs.cp.pp.event-suggestion.request";
  private static final String REPLY = "rs.pp.cp.event-suggestion.reply";
  // Event sends an unanswered request again after this time.
  private static final Duration EVENT_RETRY = Duration.ofSeconds(60);
  private static final JsonMapper JSON = new JsonMapper();
  private static final LocalDate START = LocalDate.now(ZoneId.of("Asia/Tokyo")).plusDays(30);
  private final String favourite = UUID.randomUUID().toString();
  private final String event = UUID.randomUUID().toString();
  private final FixtureProviderPortal portal =
      new FixtureProviderPortal(TestingCatalogue.syntheticCatalogue("", ""), true);

  @ParameterizedTest
  @CsvSource({"Tokyo,JP,JP-TYO", "Seoul,KR,KR-SEL"})
  void theTwoBestRatedHotelsWithRoomsAreSuggested(String city, String country, String code) {
    var request = request("Spring Festival", city, country, code, START, START.plusDays(2));
    var message = portal.answer(request);
    assertThat(message.topic()).isEqualTo(REPLY);
    assertThat(message.key()).isEqualTo(favourite);
    assertThat(message.headers().lastHeader("correlationId").value())
        .isEqualTo(request.headers().lastHeader("correlationId").value());

    var reply = JSON.readTree(message.value());
    assertThat(reply.path("favoriteId").asString()).isEqualTo(favourite);
    assertThat(reply.path("eventId").asString()).isEqualTo(event);
    assertThat(reply.path("eventCity").asString()).isEqualTo(city);
    assertThat(reply.path("eventCountry").asString()).isEqualTo(country);
    assertThat(reply.path("eventCityCode").asString()).isEqualTo(code);
    assertThat(reply.path("status").asString()).isEqualTo("SUCCESS");
    assertThat(OffsetDateTime.parse(reply.path("publishedAt").asString())).isNotNull();

    var hotels = reply.path("topProviders").valueStream().toList();
    assertThat(hotels).hasSize(2);
    for (var hotel : hotels) {
      assertThat(UUID.fromString(hotel.path("providerId").asString())).isNotNull();
      assertThat(hotel.path("accommodationProviderName").asString()).isNotBlank();
      assertThat(hotel.path("name").asString()).startsWith(city);
      assertThat(hotel.path("type").asString()).isIn("RESORT", "HOTEL", "MOTEL_HOSTEL", "HOMESTAY");
      assertThat(hotel.path("pricePerNight").asInt()).isPositive();
      assertThat(hotel.path("overallRating").asDouble()).isBetween(1.0, 5.0);
      assertThat(hotel.path("availableRooms").asInt()).isPositive();
    }
    assertThat(hotels.get(0).path("overallRating").asDouble())
        .isGreaterThanOrEqualTo(hotels.get(1).path("overallRating").asDouble());
    assertThat(reply(request).path("topProviders")).isEqualTo(reply.path("topProviders"));
  }

  @Test
  void aOneDayEventAndAnEventThatHasStartedStillGetHotels() {
    assertStatus("Parade", "JP", "JP-TYO", START, START, "SUCCESS");
    var today = START.minusDays(30);
    assertStatus("Expo", "JP", "JP-TYO", today.minusDays(3), today.plusDays(3), "SUCCESS");
  }

  @ParameterizedTest
  @CsvSource({
    "2027-01-24,2027-01-26,2027-01-23,2027-01-24,2027-01-26",
    "2027-01-24,2027-01-26,2027-01-25,2027-01-25,2027-01-26",
    "2027-01-24,2027-01-26,2027-01-26,2027-01-26,2027-01-27",
    "2027-01-24,2027-01-24,2027-01-23,2027-01-24,2027-01-25"
  })
  void checkoutFollowsTheProviderRule(
      LocalDate start, LocalDate end, LocalDate today, LocalDate arrival, LocalDate checkout) {
    assertThat(FixtureEventSuggestions.stayFor(start, end, today))
        .isEqualTo(new FixtureEventSuggestions.Stay(arrival, checkout));
  }

  @ParameterizedTest
  @CsvSource({"Tokyo,JP,JP-TYO", "Seoul,KR,KR-SEL"})
  void anEndedEventReturnsNoProvidersAfterCityMidnight(String city, String country, String code) {
    var end = LocalDate.of(2027, 1, 26);
    var request =
        new FixtureEventSuggestions.Request(
            favourite, event, "Printmaking", city, country, code, end.minusDays(2), end);
    var midnight = Instant.parse("2027-01-26T15:00:00Z");
    var before = FixtureEventSuggestions.reply(request, code::equals, midnight.minusSeconds(1));
    assertThat(before).containsEntry("status", "SUCCESS");
    var after = FixtureEventSuggestions.reply(request, code::equals, midnight);
    assertThat(after).containsEntry("status", "NO_AVAILABLE_PROVIDERS");
    assertThat(after.get("topProviders")).isEqualTo(List.of());
  }

  @Test
  void aTesterCanSeeEveryAnswerWithoutHotels() {
    var end = START.plusDays(1);
    assertStatus("Expo test no rooms", "JP", "JP-TYO", START, end, "NO_AVAILABLE_PROVIDERS");
    assertStatus("Expo test unknown location", "JP", "JP-TYO", START, end, "INVALID_LOCATION");
  }

  @Test
  void theDatesAndTheLocationAlsoDecideTheAnswer() {
    var late = START.plusYears(2);
    assertStatus("Expo", "JP", "JP-TYO", late, late.plusDays(1), "NO_AVAILABLE_PROVIDERS");
    assertStatus("Expo", "JP", "JP-XXX", START, START, "INVALID_LOCATION");
    assertStatus("Expo", "KR", "JP-TYO", START, START, "INVALID_LOCATION");
  }

  @Test
  void theEventNameChoosesWhenTheReplyArrives() {
    assertThat(sendAfter("Spring Festival")).containsExactly(Duration.ZERO);
    assertThat(sendAfter("Festival Test No Answer")).isEmpty();
    assertThat(sendAfter("Festival test repeated answer"))
        .containsExactly(Duration.ZERO, Duration.ZERO);
    assertThat(sendAfter("Festival test late answer"))
        .singleElement()
        .satisfies(delay -> assertThat(delay).isGreaterThan(EVENT_RETRY));
  }

  @ParameterizedTest
  @ValueSource(strings = {"{", "null", "{}"})
  void anUnusableRequestGetsNoReplyBecauseTheContractHasNoErrorForIt(String body) {
    assertThat(portal.answer(record(body))).isNull();
  }

  @Test
  void anEventThatEndsBeforeItStartsGetsNoReply() {
    assertThat(portal.answer(request("Expo", "Tokyo", "JP", "JP-TYO", START, START.minusDays(1))))
        .isNull();
  }

  @Test
  void aPreviouslyUnpricedCityGetsSuggestions() {
    var sapporo = request("Snow Festival", "Sapporo", "JP", "JP-SPK", START, START);
    assertThat(reply(sapporo).path("status").asString()).isEqualTo("SUCCESS");
  }

  private void assertStatus(
      String name, String country, String code, LocalDate start, LocalDate end, String status) {
    var reply = reply(request(name, "Tokyo", country, code, start, end));
    assertThat(reply.path("status").asString()).isEqualTo(status);
    assertThat(reply.path("eventCityCode").asString()).isEqualTo(code);
    assertThat(reply.path("topProviders").isArray()).isTrue();
    assertThat(reply.path("topProviders").isEmpty()).isEqualTo(!status.equals("SUCCESS"));
  }

  private List<Duration> sendAfter(String name) {
    return portal.sendAfter(request(name, "Tokyo", "JP", "JP-TYO", START, START));
  }

  private JsonNode reply(ConsumerRecord<String, byte[]> request) {
    return JSON.readTree(portal.answer(request).value());
  }

  private ConsumerRecord<String, byte[]> request(
      String name, String city, String country, String code, LocalDate start, LocalDate end) {
    return record(
        """
        {"favoriteId":"%s","eventId":"%s","eventName":"%s","eventCity":"%s","eventCountry":"%s",
        "eventCityCode":"%s","eventStartDate":"%s","eventEndDate":"%s"}\
        """
            .formatted(favourite, event, name, city, country, code, start, end));
  }

  private ConsumerRecord<String, byte[]> record(String body) {
    var record = new ConsumerRecord<String, byte[]>(REQUEST, 0, 0, favourite, body.getBytes(UTF_8));
    record.headers().add("correlationId", UUID.randomUUID().toString().getBytes(UTF_8));
    record.headers().add("replyTo", REPLY.getBytes(UTF_8));
    return record;
  }
}
