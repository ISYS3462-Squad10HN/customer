package io.roomscanner.customer.discovery.fixtures;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The stand-in follows PMS Part 1: PMS-API-01 to PMS-API-05. */
class FixturePmsTest {
  // PmsGateway shares one budget between the city list, the hotel and its rooms.
  private static final Duration PMS_WAIT = Duration.ofMillis(1_850);
  private static final JsonMapper JSON = new JsonMapper();
  private FixturePms pms = new FixturePms();

  @Test
  void citiesBelongToTheOtherSquadAndAreSorted() {
    var reply = ask("cities", "CityListRequest", "{}");
    assertThat(reply.path("type").asString()).isEqualTo("CityListResponse");
    assertThat(reply.path("source").asString()).isEqualTo("PMS");
    assertThat(reply.path("squadCode").asString()).isEqualTo("SQUAD-10");
    assertThat(reply.has("error")).isFalse();
    var cities = reply.at("/payload/items");
    assertThat(cities).hasSize(205);
    var codes = cities.valueStream().map(city -> city.path("cityCode").asString()).toList();
    assertThat(codes)
        .doesNotHaveDuplicates()
        .contains("DE-BER", "FR-PAR", "TH-BKK", "VN-HAN", "VN-SGN");
    assertThat(codes.stream().filter(code -> code.startsWith("FR-")).count()).isEqualTo(116);
    assertThat(codes.stream().filter(code -> code.startsWith("DE-")).count()).isEqualTo(77);
    assertThat(cities.valueStream())
        .allSatisfy(
            city ->
                assertThat(city.path("squadCode").asString())
                    .isEqualTo(
                        city.path("cityCode").asString().matches("(VN|TH)-.*")
                            ? "SQUAD-9"
                            : "SQUAD-4"));
  }

  @Test
  void everyAdvertisedCityHasSearchableRoomsWithTheCorrectOwner() {
    for (var city : FixturePmsHotel.City.values()) {
      var page = ask("providers", "ProviderSearchRequest", "{\"cityCode\":\"" + city.code + "\"}");
      assertThat(page.path("status").asString()).as(city.code).isEqualTo("OK");
      var provider = page.at("/payload/items/0");
      assertThat(provider.path("squadCode").asString()).as(city.code).isEqualTo(city.owner());
      var roomPage =
          ask(
              "rooms",
              "RoomListingsRequest",
              "{\"cityCode\":\""
                  + city.code
                  + "\",\"providerId\":\""
                  + provider.path("providerId").asString()
                  + "\"}");
      assertThat(roomPage.at("/payload/items").size()).as(city.code).isPositive();
    }
  }

  @Test
  void typeAndAmenitiesMustMatchTheSameRoom() {
    var both = search("\"roomTypes\":[\"DOUBLE_BED\"],\"amenities\":[\"KITCHEN\"]");
    assertThat(names(both)).contains("Hanoi Lake Hotel").doesNotContain("Hanoi Old Quarter Hotel");
    var hotel = both.at("/payload/items/0");
    assertThat(hotel.path("roomTypes")).hasSize(1);
    assertThat(hotel.path("hasPremiumDiscount").asBoolean()).isFalse();
    assertThat(hotel.at("/lowestPricePerNight/value").asString()).matches("[0-9]+[.]00");
    assertThat(hotel.at("/rating/missingSources").isArray()).isTrue();
  }

  @Test
  void pagesContinueWithoutRepeatingAHotel() {
    var first = search("\"limit\":10");
    var cursor = first.at("/payload/nextCursor").asString();
    var second = search("\"limit\":10,\"cursor\":\"" + cursor + "\"");
    assertThat(names(first)).hasSize(10).doesNotContainAnyElementsOf(names(second));
    assertThat(names(second)).isNotEmpty();
    assertThat(second.at("/payload/nextCursor").isNull()).isTrue();
    assertError(search("\"limit\":5,\"cursor\":\"" + cursor + "\""), "INVALID_CURSOR", false);
  }

  @Test
  void anySearchScoresTermsAndFiltersAndTreatsSynonymsAsOneTerm() {
    var result =
        search(
            "\"matchMode\":\"ANY\",\"q\":\"bunk bed\","
                + "\"roomTypes\":[\"SINGLE_TWIN_BED\"],\"amenities\":[\"KITCHEN\"],\"limit\":50");
    assertThat(result.path("status").asString()).isEqualTo("OK");
    var items = result.at("/payload/items").valueStream().toList();
    assertThat(items).isNotEmpty();
    var scores = items.stream().map(item -> item.path("matchScore").asInt()).toList();
    assertThat(scores).contains(2, 1);
    assertThat(scores).isSortedAccordingTo(java.util.Comparator.reverseOrder());
    assertThat(items.stream().map(item -> item.path("name").asString()).toList())
        .contains("Hanoi Backpackers Hostel", "Hanoi Lake Hotel");
  }

  @Test
  void anyWithoutFiltersReturnsAllHotelsInNameOrderWithZeroScore() {
    var result = search("\"matchMode\":\"ANY\",\"limit\":50");
    assertThat(result.path("status").asString()).isEqualTo("OK");
    assertThat(names(result)).isSorted();
    assertThat(result.at("/payload/items").valueStream())
        .allSatisfy(item -> assertThat(item.path("matchScore").asInt()).isZero());
  }

  @Test
  void anyPagesKeepTheirOrderAndRejectAnotherSearchCursor() {
    var first = search("\"matchMode\":\"ANY\",\"limit\":2");
    var cursor = first.at("/payload/nextCursor").asString();
    var second = search("\"matchMode\":\"ANY\",\"limit\":2,\"cursor\":\"" + cursor + "\"");
    assertThat(names(first)).hasSize(2).doesNotContainAnyElementsOf(names(second));
    assertThat(names(second)).isNotEmpty();
    assertError(
        search("\"matchMode\":\"ANY\",\"q\":\"hotel\",\"limit\":2,\"cursor\":\"" + cursor + "\""),
        "INVALID_CURSOR",
        false);
  }

  @Test
  void anySynonymsMatchOneTermAndAllSearchHasStableNameOrder() {
    var single = search("\"matchMode\":\"ANY\",\"q\":\"single bed\",\"limit\":50");
    var twin = search("\"matchMode\":\"ANY\",\"q\":\"twin bed\",\"limit\":50");
    assertThat(names(single)).isNotEmpty().isEqualTo(names(twin));
    assertThat(single.at("/payload/items").valueStream())
        .allSatisfy(item -> assertThat(item.path("matchScore").asInt()).isEqualTo(1));
    assertThat(names(search("\"matchMode\":\"ALL\",\"limit\":50"))).isSorted();
  }

  @Test
  void anySearchMatchesWordsRatherThanInteriorSubstrings() {
    assertThat(names(search("\"matchMode\":\"ANY\",\"q\":\"anoi\""))).isEmpty();
    assertThat(names(search("\"matchMode\":\"ANY\",\"q\":\"Hanoi\""))).isNotEmpty();
  }

  @Test
  void anyProjectsOnlyMatchingListingsUnlessTheProviderMatches() {
    var filtered = search("\"matchMode\":\"ANY\",\"roomTypes\":[\"DOUBLE_BED\"],\"limit\":50");
    var hotel =
        filtered
            .at("/payload/items")
            .valueStream()
            .filter(item -> item.path("name").asString().equals("Hanoi Old Quarter Hotel"))
            .findFirst()
            .orElseThrow();
    assertThat(hotel.path("roomTypes").valueStream().map(JsonNode::asString).toList())
        .containsExactly("DOUBLE_BED");
    assertThat(hotel.path("amenities").valueStream().map(JsonNode::asString).toList())
        .containsExactlyInAnyOrder("FREE_WIFI", "AIR_CONDITIONING", "PRIVATE_BATHROOM");
    assertThat(hotel.path("availableQuantity").asInt()).isEqualTo(4);
    assertThat(hotel.at("/lowestPricePerNight/value").asString()).isEqualTo("48.00");
    assertThat(hotel.at("/lowestPricePerNight/currency").asString()).isEqualTo("USD");

    var byName = search("\"matchMode\":\"ANY\",\"q\":\"Old Quarter\"");
    var all = byName.at("/payload/items/0");
    assertThat(all.path("availableQuantity").asInt()).isEqualTo(10);
    assertThat(all.at("/lowestPricePerNight/value").asString()).isEqualTo("36.00");
    assertThat(all.path("roomTypes").valueStream().map(JsonNode::asString).toList())
        .containsExactlyInAnyOrder("DOUBLE_BED", "SINGLE_TWIN_BED");
  }

  @Test
  void punctuationOnlyQueryDoesNotBecomeAnUnfilteredSearch() {
    assertThat(names(search("\"matchMode\":\"ANY\",\"q\":\"!!!\""))).isEmpty();
    assertThat(names(search("\"matchMode\":\"ANY\",\"q\":\"!!!\",\"roomTypes\":[\"DOUBLE_BED\"]")))
        .isNotEmpty();
  }

  @Test
  void anyCursorExpiresAfterTenMinutes() {
    var now =
        new java.util.concurrent.atomic.AtomicReference<>(Instant.parse("2027-01-01T00:00:00Z"));
    pms =
        new FixturePms(
            new java.time.Clock() {
              @Override
              public java.time.ZoneId getZone() {
                return java.time.ZoneOffset.UTC;
              }

              @Override
              public java.time.Clock withZone(java.time.ZoneId zone) {
                return this;
              }

              @Override
              public Instant instant() {
                return now.get();
              }
            });
    var first = search("\"matchMode\":\"ANY\",\"limit\":2");
    var cursor = first.at("/payload/nextCursor").asString();
    now.set(now.get().plus(Duration.ofMinutes(10)));
    assertError(
        search("\"matchMode\":\"ANY\",\"limit\":2,\"cursor\":\"" + cursor + "\""),
        "INVALID_CURSOR",
        false);
  }

  @Test
  void noMatchIsAnEmptySuccess() {
    var none = search("\"q\":\"no such hotel\"");
    assertThat(none.path("status").asString()).isEqualTo("OK");
    assertThat(names(none)).isEmpty();
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "providers|{}|CITY_REQUIRED",
        "providers|{\"cityCode\":\"JP-TYO\"}|UNKNOWN_CITY",
        "providers|{\"cityCode\":\"VN-HAN\",\"limit\":51}|INVALID_FILTER",
        "providers|{\"cityCode\":\"VN-HAN\",\"amenities\":[\"POOL\"]}|INVALID_FILTER",
        "providers|{\"cityCode\":\"VN-HAN\",\"matchMode\":\"SOME\"}|INVALID_FILTER",
        "providers|{\"cityCode\":\"VN-HAN\",\"providerId\":\"x\"}|PROVIDER_NOT_FOUND",
        "rooms|{\"cityCode\":\"VN-HAN\"}|PROVIDER_NOT_FOUND",
        "rooms|{\"cityCode\":\"VN-XXX\"}|PROVIDER_NOT_FOUND",
        "rooms|{}|CITY_REQUIRED",
        "providers|{\"cityCode\":\"VN-XXX\"}|UNKNOWN_CITY"
      })
  void everyRefusalUsesItsContractCode(String area, String payload, String code) {
    var type = area.equals("rooms") ? "RoomListingsRequest" : "ProviderSearchRequest";
    assertError(ask(area, type, payload), code, false);
  }

  @Test
  void staleLinksInACityWithoutSharedRoomsHaveScopedErrors() {
    var hotel = provider("Hanoi Lake Hotel");
    var room = rooms(hotel, "").at("/payload/items/0/roomId").asString();
    var providerArgs = "{\"cityCode\":\"VN-XXX\",\"providerId\":\"" + hotel + "\"";
    assertError(
        ask("providers", "ProviderSearchRequest", providerArgs + "}"), "PROVIDER_NOT_FOUND", false);
    assertError(
        ask("rooms", "RoomListingsRequest", providerArgs + "}"), "PROVIDER_NOT_FOUND", false);
    assertError(
        ask("rooms", "RoomListingsRequest", providerArgs + ",\"roomId\":\"" + room + "\"}"),
        "ROOM_NOT_FOUND",
        false);
  }

  @Test
  void aQueryLongerThanTheContractAllowsIsRefused() {
    assertError(search("\"q\":\"" + "a".repeat(101) + "\""), "INVALID_FILTER", false);
  }

  @Test
  void hotelsAndRoomsCanBeWithdrawnAfterASearch() {
    var hotel = provider("Hanoi Withdrawn Inn");
    assertError(rooms(hotel, ""), "PROVIDER_NOT_FOUND", false);
    var half = provider("Hanoi Changing Inn");
    var withdrawn = rooms(half, "").at("/payload/items/1/roomId").asString();
    assertError(rooms(half, ",\"roomId\":\"" + withdrawn + "\""), "ROOM_NOT_FOUND", false);
  }

  @Test
  void oneRoomCarriesItsHotel() {
    var hotel = provider("Hanoi Lake Hotel");
    var room = rooms(hotel, "").at("/payload/items/0");
    assertThat(room.get("premiumDiscount").isNull()).isTrue();
    assertThat(room.path("imageUrls")).isNotEmpty();
    var detail =
        rooms(hotel, ",\"roomId\":\"" + room.path("roomId").asString() + "\"")
            .at("/payload/items/0");
    assertThat(detail.path("name")).isEqualTo(room.path("name"));
    assertThat(detail.at("/provider/name").asString()).isEqualTo("Hanoi Lake Hotel");
  }

  @Test
  void anOutageIsAnErrorTheCallerMayRetry() {
    assertError(search("\"q\":\"test unavailable\""), "SEARCH_UNAVAILABLE", true);
    assertError(rooms(provider("Hanoi Offline Inn"), ""), "SEARCH_UNAVAILABLE", true);
  }

  @Test
  void testersChooseWhenTheReplyArrives() {
    assertThat(delays("Lake")).containsExactly(Duration.ZERO);
    assertThat(delays("test no answer")).isEmpty();
    assertThat(delays("test repeated answer")).containsExactly(Duration.ZERO, Duration.ZERO);
    assertThat(delays("test slow answer"))
        .singleElement()
        .satisfies(delay -> assertThat(delay).isBetween(Duration.ofMillis(500), PMS_WAIT));
    assertThat(delays("test late answer"))
        .singleElement()
        .satisfies(delay -> assertThat(delay).isGreaterThan(PMS_WAIT));
    assertThat(names(search("\"q\":\"test slow answer\""))).contains("Hanoi Lake Hotel");
  }

  @Test
  void theHotelChoosesWhenItsRoomsArrive() {
    assertThat(roomDelays("Hanoi Lake Hotel")).containsExactly(Duration.ZERO);
    assertThat(roomDelays("Hanoi Sen Retreat")).isEmpty();
    assertThat(roomDelays("Hanoi Tre Residence"))
        .singleElement()
        .satisfies(delay -> assertThat(delay).isGreaterThan(PMS_WAIT));
    assertThat(roomDelays("Hanoi May House")).containsExactly(Duration.ZERO, Duration.ZERO);
  }

  @Test
  void aMessageThatIsNotAContractRequestGetsNoReply() {
    var valid = envelope("cities", "CityListRequest", "{}");
    for (var broken :
        List.of(
            "not json",
            "[]",
            valid.replace("\"CP\"", "\"PP\""),
            valid.replace("SQUAD-10", "SQUAD-9"),
            valid.replace("pms.search.cities.response", "pms.search.rooms.response"),
            valid.replace("CityListRequest", "ProviderSearchRequest")))
      assertThat(pms.answer(record("cities", broken))).as(broken).isNull();
    assertThat(pms.answer(new ConsumerRecord<>("other", 0, 0, "k", valid.getBytes(UTF_8))))
        .isNull();
  }

  private static void assertError(JsonNode reply, String code, boolean retryable) {
    assertThat(reply.path("status").asString()).isEqualTo("ERROR");
    assertThat(reply.get("payload").isNull()).isTrue();
    assertThat(reply.at("/error/code").asString()).isEqualTo(code);
    assertThat(reply.at("/error/retryable").asBoolean()).isEqualTo(retryable);
    assertThat(reply.at("/error/message").asString()).isNotBlank();
  }

  private static List<String> names(JsonNode reply) {
    return reply
        .at("/payload/items")
        .valueStream()
        .map(item -> item.path("name").asString())
        .toList();
  }

  private String provider(String name) {
    return search("\"q\":\"" + name + "\"").at("/payload/items/0/providerId").asString();
  }

  private JsonNode search(String criteria) {
    return ask("providers", "ProviderSearchRequest", hanoi(criteria));
  }

  private JsonNode rooms(String provider, String extra) {
    return ask(
        "rooms", "RoomListingsRequest", hanoi("\"providerId\":\"" + provider + "\"" + extra));
  }

  private List<Duration> delays(String text) {
    var body = envelope("providers", "ProviderSearchRequest", hanoi("\"q\":\"" + text + "\""));
    return pms.sendAfter(record("providers", body));
  }

  private List<Duration> roomDelays(String hotel) {
    var payload = hanoi("\"providerId\":\"" + provider(hotel) + "\"");
    return pms.sendAfter(record("rooms", envelope("rooms", "RoomListingsRequest", payload)));
  }

  private static String hanoi(String criteria) {
    return "{\"cityCode\":\"VN-HAN\"," + criteria + "}";
  }

  private JsonNode ask(String area, String type, String payload) {
    var request = record(area, envelope(area, type, payload));
    var reply = pms.answer(request);
    assertThat(reply.topic()).isEqualTo("pms.search." + area + ".response");
    assertThat(reply.key()).isEqualTo(request.key());
    var body = JSON.readTree(reply.value());
    var sent = JSON.readTree(request.value());
    assertThat(body.path("correlationId")).isEqualTo(sent.path("correlationId"));
    assertThat(body.path("messageId")).isNotEqualTo(sent.path("messageId"));
    return body;
  }

  private static ConsumerRecord<String, byte[]> record(String area, String body) {
    return new ConsumerRecord<>(
        "pms.search." + area + ".request", 0, 0, "key", body.getBytes(UTF_8));
  }

  private static String envelope(String area, String type, String payload) {
    return """
    {"messageId":"%s","correlationId":"%s","type":"%s","version":1,"source":"CP",
     "squadCode":"SQUAD-10","replyTo":"pms.search.%s.response","attempt":1,"sentAt":"%s","payload":%s}\
    """
        .formatted(UUID.randomUUID(), UUID.randomUUID(), type, area, Instant.now(), payload);
  }
}
