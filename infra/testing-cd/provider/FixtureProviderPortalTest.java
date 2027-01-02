package io.roomscanner.customer.discovery.fixtures;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The Testing stand-in must keep the published CP–PP message contract. */
class FixtureProviderPortalTest {
  private static final String SEARCH = "rs.cp.pp.room-search.request";
  private static final String SEARCH_REPLY = "rs.pp.cp.room-search.reply";
  private static final String ROOMS = "rs.cp.pp.provider-rooms.request";
  private static final String ROOMS_REPLY = "rs.pp.cp.provider-rooms.reply";
  private static final String TOKYO =
      "\"matchMode\":\"EXACT\",\"city\":\"Tokyo\",\"country\":\"JP\",\"cityCode\":\"JP-TYO\"";
  private static final String LEGACY =
      "\"city\":\"Tokyo\",\"country\":\"JP\",\"cityCode\":\"JP-TYO\"";
  private static final JsonMapper JSON = new JsonMapper();
  private final String id = UUID.randomUUID().toString();
  private final FixtureProviderPortal portal =
      new FixtureProviderPortal(TestingCatalogue.syntheticCatalogue("KR-SEL", ""));

  @Test
  void searchRepliesOnTheContractTopicWithTheSameCorrelation() {
    var reply = answer(SEARCH, SEARCH_REPLY, "{" + TOKYO + ",\"limit\":2}");
    assertThat(reply.topic()).isEqualTo(SEARCH_REPLY);
    assertThat(reply.key()).isEqualTo(id);
    assertThat(new String(reply.headers().lastHeader("correlationId").value(), UTF_8))
        .isEqualTo(id);
    var page = body(reply);
    assertThat(page.path("matchMode").asString()).isEqualTo("EXACT");
    assertThat(page.path("status").asString()).isEqualTo("SUCCESS");
    assertThat(page.path("items").size()).isEqualTo(2);
    assertThat(page.path("hasMore").asBoolean()).isTrue();
    var provider = page.path("items").get(0);
    assertThat(provider.path("cityCode").asString()).isEqualTo("JP-TYO");
    assertThat(provider.path("totalAvailableRooms").isInt()).isTrue();
    assertThat(provider.path("startingPricePerNight").isNumber()).isTrue();
    // CP owns ratings. The contract forbids PP from sending them.
    assertThat(provider.has("overallRating") || provider.has("reviewCount")).isFalse();
  }

  @Test
  void everySampleMarketSupportsSearchAndRoomLookup() {
    var markets = FixtureMarkets.all();
    assertThat(markets).hasSizeGreaterThan(1700);
    for (var market : markets) {
      var request =
          """
          {"matchMode":"EXACT","city":"%s","country":"%s","cityCode":"%s","limit":10}
          """
              .formatted(market.city(), market.code().substring(0, 2), market.code());
      var page =
          body(
              answer(
                  new FixtureProviderPortal(TestingCatalogue.syntheticCatalogue("", "")),
                  SEARCH,
                  SEARCH_REPLY,
                  request));
      assertThat(page.path("status").asString()).as(market.code()).isEqualTo("SUCCESS");
      assertThat(page.path("items").size()).as(market.code()).isPositive();
      var provider = page.path("items").get(0).path("providerId").asString();
      var rooms =
          """
          {"providerId":"%s","cityCode":"%s"}
          """
              .formatted(provider, market.code());
      var listing = body(answer(ROOMS, ROOMS_REPLY, rooms));
      assertThat(listing.path("status").asString()).as(market.code()).isEqualTo("SUCCESS");
      assertThat(listing.path("rooms").size()).as(market.code()).isPositive();
    }
  }

  @Test
  void emptyMarketIsASuccessWithAnExplicitNullCursor() {
    var page = body(answer(SEARCH, SEARCH_REPLY, "{" + TOKYO + ",\"q\":\"none\",\"limit\":10}"));
    assertThat(page.path("status").asString()).isEqualTo("SUCCESS");
    assertThat(page.path("items").isEmpty()).isTrue();
    assertThat(page.get("nextCursor").isNull()).isTrue();
    assertThat(page.path("hasMore").asBoolean()).isFalse();
  }

  @Test
  void cursorsCannotCrossSearchModes() {
    var exact = page(TOKYO, null);
    var legacy = page(LEGACY, null);
    assertFailure(page(TOKYO, legacy.get("nextCursor")), "ERR_INVALID_CURSOR");
    var rejected = page(LEGACY, exact.get("nextCursor"));
    assertThat(rejected.has("matchMode")).isFalse();
    assertFailureBody(rejected, "ERR_INVALID_CURSOR");
    assertNextPage(LEGACY, legacy);
    assertNextPage(TOKYO, exact);
  }

  @Test
  void exactCursorsUseTheSameNormalizedNameAsMatching() {
    assertNextPage(TOKYO, page(TOKYO + ",\"q\":\"  \"", null));
    assertNextPage(TOKYO + ",\"q\":\"tokyo\"", page(TOKYO + ",\"q\":\" Tokyo \"", null));
  }

  private void assertNextPage(String criteria, JsonNode first) {
    assertThat(first.path("hasMore").asBoolean()).isTrue();
    var second = page(criteria, first.get("nextCursor"));
    assertThat(second.path("status").asString()).isEqualTo("SUCCESS");
    assertThat(second.path("items").size()).isEqualTo(1);
    assertThat(second.get("items")).isNotEqualTo(first.get("items"));
  }

  private JsonNode page(String criteria, JsonNode cursor) {
    var request = "{" + criteria + ",\"limit\":1,\"cursor\":" + cursor + "}";
    return body(answer(SEARCH, SEARCH_REPLY, request));
  }

  @Test
  void typedFailuresKeepTheModeAndCarryNoRows() {
    var cursor = answer(SEARCH, SEARCH_REPLY, "{" + TOKYO + ",\"cursor\":\"old\",\"limit\":10}");
    assertFailure(body(cursor), "ERR_INVALID_CURSOR");
    var market = TOKYO.replace("\"JP\"", "\"KR\"");
    assertFailure(
        body(answer(SEARCH, SEARCH_REPLY, "{" + market + ",\"limit\":10}")),
        "ERR_INVALID_LOCATION");
  }

  @Test
  void aRequestWithoutAModeGetsTheOlderOrMatchingAndNoEcho() {
    // The contract's homestayWithWifi example. No Tokyo provider meets every criterion at once.
    var criteria =
        """
        ,"q":"Single Bed Free WiFi Homestay","roomTypes":["SINGLE_TWIN_BED"],
        "categories":["HOMESTAY"],"amenities":["FREE_WIFI"],"checkInDate":"2027-01-12",
        "checkOutDate":"2027-01-15","roomQuantity":1,"adults":2,"children":0,"cursor":null}\
        """;
    var exact = body(answer(SEARCH, SEARCH_REPLY, "{" + TOKYO + ",\"limit\":10" + criteria));
    assertThat(exact.path("items").isEmpty()).isTrue();

    var first = body(answer(SEARCH, SEARCH_REPLY, "{" + LEGACY + ",\"limit\":5" + criteria));
    assertThat(first.has("matchMode")).isFalse();
    assertThat(first.path("status").asString()).isEqualTo("SUCCESS");
    assertThat(first.path("items").size()).isEqualTo(5);
    assertThat(first.path("hasMore").asBoolean()).isTrue();
    var next = criteria.replace("\"cursor\":null", "\"cursor\":" + first.get("nextCursor"));
    var second = body(answer(SEARCH, SEARCH_REPLY, "{" + LEGACY + ",\"limit\":5" + next));
    assertThat(second.path("items").isEmpty()).isFalse();
    assertThat(second.path("items").get(0)).isNotIn(first.path("items").valueStream().toList());
  }

  @Test
  void anyOneCriterionIsEnoughWithoutAMode() {
    assertThat(legacyNames(""))
        .contains("Tokyo Aoyama House", "Tokyo Bay Hotel", "Tokyo Kumo House");
    assertThat(legacyNames(",\"categories\":[\"HOMESTAY\"]"))
        .contains("Tokyo Kumo House")
        .doesNotContain("Tokyo Bay Hotel");
    assertThat(legacyNames(",\"categories\":[\"HOMESTAY\"],\"roomTypes\":[\"BUNK_BED\"]"))
        .contains("Tokyo Kumo House", "Tokyo Aoyama House")
        .doesNotContain("Tokyo Bay Hotel");
    assertThat(legacyNames(",\"q\":\"kitchen\""))
        .contains("Tokyo Bay Hotel")
        .doesNotContain("Tokyo Aoyama House");
    assertThat(legacyNames(",\"q\":\"nothing-like-this\"")).isEmpty();
  }

  @Test
  void failuresWithoutAModeCarryNoEcho() {
    var cursor = answer(SEARCH, SEARCH_REPLY, "{" + LEGACY + ",\"cursor\":\"old\",\"limit\":10}");
    var market = LEGACY.replace("\"JP\"", "\"KR\"");
    var location = answer(SEARCH, SEARCH_REPLY, "{" + market + ",\"limit\":10}");
    assertThat(body(cursor).path("error").path("errorCode").asString())
        .isEqualTo("ERR_INVALID_CURSOR");
    assertThat(body(location).path("error").path("errorCode").asString())
        .isEqualTo("ERR_INVALID_LOCATION");
    assertThat(body(cursor).has("matchMode") || body(location).has("matchMode")).isFalse();
  }

  private java.util.List<String> legacyNames(String criteria) {
    var reply = answer(SEARCH, SEARCH_REPLY, "{" + LEGACY + criteria + ",\"limit\":50}");
    return body(reply)
        .path("items")
        .valueStream()
        .map(item -> item.path("providerName").asString())
        .toList();
  }

  @Test
  void unknownModeOrUnreadableBodyFailsWithoutGuessingTheMode() {
    for (String request : new String[] {"{\"matchMode\":\"FULL_TEXT_V1\"}", "not json", "[]"}) {
      var page = body(answer(SEARCH, SEARCH_REPLY, request));
      assertThat(page.has("matchMode")).isFalse();
      assertThat(page.path("status").asString()).isEqualTo("FAILURE");
      assertThat(page.path("error").path("errorCode").asString()).isEqualTo("ERR_INVALID_REQUEST");
    }
  }

  @Test
  void unavailableProviderSendsNothingSoCpExercisesItsTimeout() {
    var seoul = TOKYO.replace("Tokyo", "Seoul").replace("JP-TYO", "KR-SEL").replace("JP", "KR");
    assertThat(answer(SEARCH, SEARCH_REPLY, "{" + seoul + ",\"limit\":10}")).isNull();
  }

  @Test
  void searchRejectsUnknownMarkets() {
    var criteria = TOKYO.replace("Tokyo", "Unknown").replace("JP-TYO", "JP-XXX");
    assertFailureBody(page(criteria, null), "ERR_INVALID_LOCATION");
  }

  @Test
  void refusesAReplyAddressOutsideTheContract() {
    assertThat(answer(SEARCH, "rs.cp.pp.payment-settlement", "{" + TOKYO + ",\"limit\":1}"))
        .isNull();
    assertThat(answer("rs.cp.pp.booking-create.request", SEARCH_REPLY, "{}")).isNull();
  }

  @Test
  void roomsBindTheProviderMarketAndRequestedRoom() {
    String provider = FixtureDiscoveryApplication.SPLIT_ID;
    String request = "\"providerId\":\"" + provider + "\",\"cityCode\":\"JP-TYO\"";
    var list = body(answer(ROOMS, ROOMS_REPLY, "{" + request + ",\"roomQuantity\":1}"));
    assertThat(list.path("status").asString()).isEqualTo("SUCCESS");
    assertThat(list.path("providerId").asString()).isEqualTo(provider);
    assertThat(list.path("cityCode").asString()).isEqualTo("JP-TYO");
    assertThat(list.path("rooms").size()).isEqualTo(2);
    var room = list.path("rooms").get(0);
    assertThat(room.path("availableQuantity").isInt()).isTrue();
    assertThat(room.path("images").isArray()).isTrue();
    assertThat(room.get("discountPolicy").isNull()).isTrue();

    String roomId = room.path("roomId").asString();
    var detail =
        body(answer(ROOMS, ROOMS_REPLY, "{" + request + ",\"roomId\":\"" + roomId + "\"}"));
    assertThat(detail.path("rooms").size()).isEqualTo(1);
    assertThat(detail.path("rooms").get(0).path("roomId").asString()).isEqualTo(roomId);
  }

  @Test
  void scopedRoomRefusalsEchoOnlyTheRequestedMarketWithThePublishedError() {
    String provider = FixtureDiscoveryApplication.ELIGIBLE_ID;
    var tokyo = rooms(provider, ",\"cityCode\":\"JP-TYO\"");
    var coastal = rooms(provider, ",\"cityCode\":\"JP-CVZ\"");
    assertThat(tokyo.path("status").asString()).isEqualTo("SUCCESS");
    assertThat(coastal.path("status").asString()).isEqualTo("SUCCESS");
    String tokyoRoom = tokyo.path("rooms").get(0).path("roomId").asString();
    String coastalRoom = coastal.path("rooms").get(0).path("roomId").asString();
    assertThat(tokyoRoom).isNotEqualTo(coastalRoom);

    assertScopedNotFound(provider, "KR-SEL", null);
    assertScopedNotFound(provider, "JP-CVZ", tokyoRoom);
    assertScopedNotFound(provider, "JP-TYO", coastalRoom);
  }

  private void assertScopedNotFound(String provider, String market, String roomId) {
    String fields = ",\"cityCode\":\"" + market + "\"";
    if (roomId != null) fields += ",\"roomId\":\"" + roomId + "\"";
    var missing = rooms(provider, fields);
    assertThat(missing.path("status").asString()).isEqualTo("NOT_FOUND");
    assertThat(missing.path("providerId").asString()).isEqualTo(provider);
    assertThat(missing.path("cityCode").asString()).isEqualTo(market);
    assertThat(missing.path("rooms").isArray()).isTrue();
    assertThat(missing.path("rooms").isEmpty()).isTrue();
    assertThat(missing.path("error").path("errorCode").asString()).isEqualTo("ERR_ROOM_NOT_FOUND");
    assertThat(missing.path("error").path("message").asString()).isNotBlank();
  }

  @Test
  void datedRoomsOfferPremiumMembersADiscountExceptBunkRooms() {
    var hostel = FixtureBookingScenario.room("JP-TYO", "Nami Hostel");
    var arrival = LocalDate.now().plusDays(30);
    var request =
        "{\"providerId\":\"%s\",\"cityCode\":\"JP-TYO\",\"checkInDate\":\"%s\",\"checkOutDate\":\"%s\"}"
            .formatted(hostel.providerId(), arrival, arrival.plusDays(2));
    var rooms = body(answer(ROOMS, ROOMS_REPLY, request)).path("rooms");
    assertThat(rooms.get(0).path("roomType").asString()).isEqualTo("BUNK_BED");
    assertThat(rooms.get(0).get("discountPolicy").isNull()).isTrue();
    var offer = rooms.get(1).path("discountPolicy");
    assertThat(offer.path("policyId").asString()).isNotBlank();
    assertThat(offer.path("packageName").asString()).isEqualTo("Premium Stay 10% Off");
    assertThat(offer.path("discountPercentage").asInt()).isEqualTo(10);
    assertThat(offer.path("eligibleMembership").asString()).isEqualTo("PREMIUM");
  }

  @Test
  void roomsUseStayAvailabilityAndReportAnUnknownProvider() {
    var arrival = LocalDate.now().plusDays(30);
    String stay =
        ",\"cityCode\":\"JP-TYO\",\"checkInDate\":\""
            + arrival
            + "\",\"checkOutDate\":\""
            + arrival.plusDays(2)
            + "\",\"roomQuantity\":3}";
    var available =
        body(
            answer(
                ROOMS,
                ROOMS_REPLY,
                "{\"providerId\":\"" + FixtureDiscoveryApplication.SPLIT_ID + "\"" + stay));
    assertThat(available.path("rooms").size()).isEqualTo(1);
    assertThat(available.path("rooms").get(0).path("availableQuantity").asInt()).isEqualTo(3);

    var missing =
        body(answer(ROOMS, ROOMS_REPLY, "{\"providerId\":\"" + UUID.randomUUID() + "\"" + stay));
    assertThat(missing.path("status").asString()).isEqualTo("NOT_FOUND");
    assertThat(missing.path("cityCode").asString()).isEqualTo("JP-TYO");
    assertThat(missing.path("rooms").isEmpty()).isTrue();
    assertThat(missing.path("error").path("errorCode").asString()).isEqualTo("ERR_ROOM_NOT_FOUND");
  }

  @Test
  void readableButInvalidRequestsKeepTheirModeAndProvider() {
    assertFailure(
        body(answer(SEARCH, SEARCH_REPLY, "{" + TOKYO + ",\"limit\":0}")), "ERR_INVALID_REQUEST");
    String provider = FixtureDiscoveryApplication.SPLIT_ID;
    for (String fields :
        new String[] {
          ",\"cityCode\":\"JP-TYO\",\"roomQuantity\":0",
          ",\"cityCode\":\"JP-TYO\",\"checkInDate\":\"2027-01-15\",\"checkOutDate\":\"2027-01-12\""
        }) {
      var rooms =
          body(answer(ROOMS, ROOMS_REPLY, "{\"providerId\":\"" + provider + "\"" + fields + "}"));
      assertThat(rooms.path("status").asString()).isEqualTo("FAILURE");
      assertThat(rooms.path("providerId").asString()).isEqualTo(provider);
      assertThat(rooms.path("error").path("errorCode").asString()).isEqualTo("ERR_INVALID_REQUEST");
    }
  }

  /** The optional cityCode keeps unscoped requests compatible with the provider's legacy reply. */
  @Test
  void requestWithoutCityReturnsEveryRoomOfTheProvider() {
    String provider = FixtureDiscoveryApplication.ELIGIBLE_ID;
    String stay = ",\"checkInDate\":\"2027-01-12\",\"checkOutDate\":\"2027-01-15\"";
    var expected = new java.util.HashSet<String>();
    for (var market : FixtureMarkets.all()) {
      String city = ",\"cityCode\":\"" + market.code() + "\"";
      rooms(provider, city + stay)
          .path("rooms")
          .forEach(r -> expected.add(r.path("roomId").asString()));
    }

    var all = rooms(provider, stay);

    assertThat(all.path("status").asString()).isEqualTo("SUCCESS");
    assertThat(all.has("cityCode")).isFalse();
    assertThat(all.path("rooms").valueStream().map(r -> r.path("roomId").asString()))
        .doesNotHaveDuplicates()
        .containsExactlyInAnyOrderElementsOf(expected);
    for (String room : expected) {
      var detail = rooms(provider, ",\"roomId\":\"" + room + "\"" + stay);
      assertThat(detail.path("status").asString()).isEqualTo("SUCCESS");
      assertThat(detail.path("rooms")).hasSize(1);
    }
  }

  private JsonNode rooms(String provider, String fields) {
    return body(answer(ROOMS, ROOMS_REPLY, "{\"providerId\":\"" + provider + "\"" + fields + "}"));
  }

  @Test
  void missingBodyOrHeaderValueNeverEscapesTheListener() {
    for (String[] exchange : new String[][] {{SEARCH, SEARCH_REPLY}, {ROOMS, ROOMS_REPLY}}) {
      var record = new ConsumerRecord<String, byte[]>(exchange[0], 0, 0, id, null);
      record.headers().add("correlationId", id.getBytes(UTF_8));
      record.headers().add("replyTo", exchange[1].getBytes(UTF_8));
      assertThat(body(portal.answer(record)).path("status").asString()).isEqualTo("FAILURE");
      record.headers().remove("replyTo").add("replyTo", null);
      assertThat(portal.answer(record)).isNull();
    }
  }

  private void assertFailure(JsonNode page, String code) {
    assertThat(page.path("matchMode").asString()).isEqualTo("EXACT");
    assertFailureBody(page, code);
  }

  private void assertFailureBody(JsonNode page, String code) {
    assertThat(page.path("status").asString()).isEqualTo("FAILURE");
    assertThat(page.path("items").isEmpty()).isTrue();
    assertThat(page.get("nextCursor").isNull()).isTrue();
    assertThat(page.path("hasMore").asBoolean()).isFalse();
    assertThat(page.path("error").path("errorCode").asString()).isEqualTo(code);
  }

  private ProducerRecord<String, byte[]> answer(String topic, String replyTo, String request) {
    return answer(portal, topic, replyTo, request);
  }

  private ProducerRecord<String, byte[]> answer(
      FixtureProviderPortal target, String topic, String replyTo, String request) {
    var record = new ConsumerRecord<String, byte[]>(topic, 0, 0, id, request.getBytes(UTF_8));
    record.headers().add("correlationId", id.getBytes(UTF_8));
    record.headers().add("replyTo", replyTo.getBytes(UTF_8));
    return target.answer(record);
  }

  private static JsonNode body(ProducerRecord<String, byte[]> reply) {
    return JSON.readTree(reply.value());
  }
}
