package io.roomscanner.customer.discovery;

import static org.assertj.core.api.Assertions.assertThat;

import io.roomscanner.customer.discovery.fixtures.FixtureDiscoveryApplication;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      FixtureDiscoveryApplication.NO_DATABASE,
      "fixture.outage-market=JP-AAB",
      "fixture.retry-market=JP-AMX"
    })
@Import(FixtureDiscoveryApplication.class)
class ProviderSearchHttpTest {
  private static final String TOKYO = "?city=Tokyo&country=JP&cityCode=JP-TYO";
  private static final String EXACT =
      "&limit=1&roomTypes=DOUBLE_BED&amenities=FREE_WIFI&amenities=KITCHEN";
  private static final String STAY =
      "&checkInDate=2027-01-12&checkOutDate=2027-01-15&roomQuantity=1&adults=2&children=0";
  private final HttpClient client = HttpClient.newHttpClient();
  private final JsonMapper json = new JsonMapper();
  @LocalServerPort private int port;

  @Test
  void exactResultChecksOneRoomBeforePagingAndUsesOnlyEligiblePriceAndQuantity() throws Exception {
    var response = get(TOKYO + EXACT + STAY);
    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(response.headers().firstValue("Cache-Control")).contains("no-store");
    var page = json.readTree(response.body());
    assertThat(page.path("items").size()).isEqualTo(1);
    var item = page.path("items").get(0);
    assertThat(item.path("providerId").asText()).isEqualTo(FixtureDiscoveryApplication.ELIGIBLE_ID);
    assertThat(item.path("totalAvailableRooms").asInt()).isEqualTo(4);
    assertThat(item.path("startingPricePerNight").asInt()).isEqualTo(58);
    assertThat(page.path("hasMore").asBoolean()).isTrue();
    var next =
        json.readTree(
            get(TOKYO + EXACT + STAY + "&cursor=" + page.path("nextCursor").asText()).body());
    assertThat(next.path("items").get(0).path("providerName").asText())
        .isEqualTo("Tokyo Hikari Suites");
    assertThat(next.path("items").get(0).path("startingPricePerNight").asInt()).isEqualTo(61);
    assertThat(next.path("items").get(0).path("totalAvailableRooms").asInt()).isEqualTo(2);
  }

  @Test
  void fullTextNeverFallsBackToExactOrPms() throws Exception {
    assertError(get(TOKYO + "&matchMode=FULL_TEXT_V1&q=Tokyo"), 503, "SEARCH_UNAVAILABLE");
    assertError(get(TOKYO + "&matchMode=ANY"), 400, "VALIDATION_FAILED");
    assertError(
        get(TOKYO + "&matchMode=FULL_TEXT_V1&matchMode=FULL_TEXT_V1"), 400, "VALIDATION_FAILED");
    assertError(
        get("?city=Hanoi&country=VN&cityCode=VN-HAN&matchMode=FULL_TEXT_V1"),
        400,
        "VALIDATION_FAILED");
  }

  @Test
  void installedLocalSourceDoesNotHideDisconnectedPartner() throws Exception {
    assertThat(get(TOKYO + STAY).statusCode()).isEqualTo(200);
    var partner = get("?city=Hanoi&country=VN&cityCode=VN-HAN");
    assertThat(partner.statusCode()).isEqualTo(503);
    assertThat(partner.body()).contains("NOT_CONNECTED");
    var outage = get("?city=Abiko&country=JP&cityCode=JP-AAB");
    assertThat(outage.statusCode()).isEqualTo(503);
    assertThat(outage.body())
        .contains("SEARCH_UNAVAILABLE", "traceId")
        .doesNotContain("NOT_CONNECTED");
  }

  @Test
  void emptyResultIsSuccessful() throws Exception {
    var response = get(TOKYO + STAY + "&q=nonexistent");
    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(response.body())
        .contains("\"items\":[]", "\"nextCursor\":null", "\"hasMore\":false");
    assertThat(get(TOKYO + "&checkInDate=2099-02-15&checkOutDate=2099-02-16").body())
        .contains("\"items\":[]");
  }

  @Test
  void seoulSearchListAndDetailAgreeOnTheSuggestedStay() throws Exception {
    var today = java.time.LocalDate.now(java.time.ZoneId.of("Asia/Seoul"));
    String dates = "&checkInDate=" + today.plusDays(1) + "&checkOutDate=" + today.plusDays(2);
    var results =
        json.readTree(get("?city=Seoul&country=KR&cityCode=KR-SEL" + dates).body()).path("items");
    assertThat(results.size()).isEqualTo(10);
    for (var result : results) {
      String id = result.path("providerId").asText();
      String market = "?cityCode=KR-SEL" + dates;
      var list = json.readTree(rooms(id, market).body());
      assertThat(list.path("providerName")).isEqualTo(result.path("providerName"));
      assertThat(list.path("category")).isEqualTo(result.path("category"));
      var room = list.path("rooms").get(0);
      assertThat(room.path("availableQuantity").asInt()).isPositive();
      assertThat(json.readTree(rooms(id, "/" + room.path("roomId").asText() + market).body()))
          .isEqualTo(room);
      assertError(rooms(id, "?cityCode=KR-PUS" + dates), 404, "NOT_FOUND");
    }
  }

  @Test
  void listsRoomsForTheSelectedProviderAndUsesRequestedStay() throws Exception {
    String market = "?cityCode=JP-TYO";
    String dates = "&checkInDate=2027-01-12&checkOutDate=2027-01-15";
    var response = rooms(FixtureDiscoveryApplication.SPLIT_ID, market + dates + "&roomQuantity=3");
    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(response.headers().firstValue("Cache-Control")).contains("no-store");
    var body = json.readTree(response.body());
    assertThat(body.path("providerId").asText()).isEqualTo(FixtureDiscoveryApplication.SPLIT_ID);
    assertThat(body.path("providerName").asText()).isEqualTo("Tokyo Akasaka Hotel");
    assertThat(body.path("rooms").size()).isEqualTo(1);
    var room = body.path("rooms").get(0);
    assertThat(room.path("roomName").asText()).isEqualTo("Twin Room");
    assertThat(room.path("availableQuantity").asInt()).isEqualTo(3);
    assertThat(room.has("listedQuantity")).isFalse();
    assertThat(room.path("discountPolicy").isNull()).isTrue();

    var catalogue = json.readTree(rooms(FixtureDiscoveryApplication.SPLIT_ID, market).body());
    assertThat(catalogue.path("rooms").size()).isEqualTo(2);
    var listing = catalogue.path("rooms").get(1);
    assertThat(listing.path("roomId").asText()).isEqualTo(room.path("roomId").asText());
    assertThat(listing.path("stockBasis").asText()).isEqualTo("CATALOGUE");
    assertThat(listing.path("listedQuantity").asInt()).isEqualTo(3);
    assertThat(listing.has("availableQuantity")).isFalse();
  }

  @Test
  void roomListDistinguishesInvalidMarketSelectionEmptyStayAndOutage() throws Exception {
    String provider = FixtureDiscoveryApplication.ELIGIBLE_ID;
    assertThat(rooms(provider, "").statusCode()).isEqualTo(400);
    assertThat(rooms(provider, "?cityCode=JP-TYO&adults=3").statusCode()).isEqualTo(400);
    assertError(rooms(provider, "?cityCode=JP-AAB"), 503, "SERVICE_UNAVAILABLE");
    assertError(
        rooms(provider, "/8066289a-0909-3279-accb-2793d187e541?cityCode=JP-AAB"),
        503,
        "SERVICE_UNAVAILABLE");
    assertThat(rooms(provider, "?cityCode=JP-TYO").statusCode()).isEqualTo(200);
    assertThat(rooms(provider, "?cityCode=KR-SEL").statusCode()).isEqualTo(404);
    assertThat(rooms("01a1f640-bc00-7cf6-bcad-121d5cd73111", "?cityCode=JP-TYO").statusCode())
        .isEqualTo(404);
    var empty = rooms(provider, "?cityCode=JP-TYO&checkInDate=2099-02-02&checkOutDate=2099-02-04");
    assertThat(empty.statusCode()).isEqualTo(200);
    assertThat(json.readTree(empty.body()).path("rooms").isEmpty()).isTrue();
    assertThat(rooms("01a1f640-bc00-7cf6-bcad-121d5cd73072", "?cityCode=KR-SEL").statusCode())
        .isEqualTo(503);
  }

  @Test
  void freshRoomDetailMatchesTheIdFromTheSelectedProvidersList() throws Exception {
    String provider = FixtureDiscoveryApplication.SPLIT_ID;
    String market = "?cityCode=JP-TYO";
    String dates = "&checkInDate=2027-01-12&checkOutDate=2027-01-15";
    var list = json.readTree(rooms(provider, market + dates + "&roomQuantity=3").body());
    var selected = list.path("rooms").get(0);
    String roomPath = "/" + selected.path("roomId").asText();
    var detail = rooms(provider, roomPath + market + dates);
    assertThat(detail.statusCode()).isEqualTo(200);
    assertThat(detail.headers().firstValue("Cache-Control")).contains("no-store");
    assertThat(json.readTree(detail.body())).isEqualTo(selected);
    assertError(
        rooms(FixtureDiscoveryApplication.ELIGIBLE_ID, roomPath + market), 404, "NOT_FOUND");
    assertError(rooms(provider, roomPath + "?cityCode=KR-SEL" + dates), 404, "NOT_FOUND");
    assertError(rooms(provider, roomPath), 400, "VALIDATION_FAILED");
    assertError(
        rooms(provider, roomPath + market + dates + "&roomQuantity=3"), 400, "VALIDATION_FAILED");
    assertError(rooms(provider, roomPath + market + dates + "&adults=4"), 400, "VALIDATION_FAILED");
    assertError(rooms(provider, "/malformed" + market), 400, "VALIDATION_FAILED");
  }

  @Test
  void roomDetailDistinguishesExpiredAvailabilityAndCatalogueStock() throws Exception {
    String provider = FixtureDiscoveryApplication.SPLIT_ID;
    String market = "?cityCode=JP-TYO";
    var list = json.readTree(rooms(provider, market).body());
    var selected = list.path("rooms").get(0);
    String roomPath = "/" + selected.path("roomId").asText();
    var catalogue = rooms(provider, roomPath + market);
    assertThat(catalogue.statusCode()).isEqualTo(200);
    assertThat(json.readTree(catalogue.body())).isEqualTo(selected);
    var changedStay =
        rooms(provider, roomPath + market + "&checkInDate=2099-02-02&checkOutDate=2099-02-04");
    assertThat(changedStay.statusCode()).isEqualTo(200);
    var stale = json.readTree(changedStay.body());
    assertThat(stale.path("roomId").asText()).isEqualTo(selected.path("roomId").asText());
    assertThat(stale.path("stockBasis").asText()).isEqualTo("STAY_AVAILABILITY");
    assertThat(stale.path("availableQuantity").asInt()).isZero();
    assertError(
        rooms("01a1f640-bc00-7cf6-bcad-121d5cd73072", roomPath + "?cityCode=KR-SEL"),
        503,
        "SERVICE_UNAVAILABLE");
  }

  private HttpResponse<String> rooms(String id, String suffix) throws Exception {
    var uri = URI.create("http://localhost:" + port + "/providers/" + id + "/rooms" + suffix);
    var request = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(10)).GET().build();
    return client.send(request, HttpResponse.BodyHandlers.ofString());
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "&amenities=UNKNOWN",
        "&checkInDate=2027-01-12",
        "&checkInDate=2027-02-30&checkOutDate=2027-03-02",
        "&checkInDate=2027-01-15&checkOutDate=2027-01-12",
        "&roomQuantity=21",
        "&adults=abc",
        "&children=-1",
        "&limit=0",
        "&city=Seoul",
        "&cursor=",
        "&cursor=invalid"
      })
  void rejectsBadRequestParameters(String additional) throws Exception {
    assertError(get(TOKYO + additional), 400, "VALIDATION_FAILED");
  }

  @Test
  void distinguishesInvalidPartyAndStayLengthFromAnOutage() throws Exception {
    var party = get(TOKYO + "&roomQuantity=3&adults=1&children=1");
    assertError(party, 400, "VALIDATION_FAILED");
    assertThat(json.readTree(party.body()).at("/details/0/issue").asText())
        .isEqualTo("ROOMS_EXCEED_GUESTS");

    var thirty = "&checkInDate=2027-01-12&checkOutDate=2027-02-11";
    assertThat(get(TOKYO + thirty).statusCode()).isEqualTo(200);
    var thirtyOne = thirty.replace("02-11", "02-12");
    var longStay = get(TOKYO + thirtyOne);
    assertError(longStay, 400, "VALIDATION_FAILED");
    assertThat(json.readTree(longStay.body()).at("/details/0/issue").asText())
        .isEqualTo("STAY_TOO_LONG");
    assertThat(get("?city=Hanoi&country=VN&cityCode=VN-HAN" + thirtyOne).statusCode())
        .isEqualTo(get("?city=Hanoi&country=VN&cityCode=VN-HAN").statusCode());
  }

  @Test
  void rejectsAnUnconfiguredMarketAndResolvesAnOmittedCode() throws Exception {
    assertError(get("?city=Kyoto&country=JP&cityCode=JP-TYO"), 400, "VALIDATION_FAILED");
    assertThat(get("?city=Tokyo&country=JP" + EXACT).body())
        .contains(FixtureDiscoveryApplication.ELIGIBLE_ID);
  }

  @Test
  void resolvesNewMarketsAndScopesRoomLinksToTheOriginalCity() throws Exception {
    var match =
        json.readTree(get("?city=Kyoto&country=JP&cityCode=JP-KYO").body()).path("items").get(0);
    assertThat(match.path("cityCode").asText()).isEqualTo("JP-KYO");
    var id = match.path("providerId").asText();
    var list = rooms(id, "?cityCode=JP-KYO");
    var room = json.readTree(list.body()).path("rooms").get(0).path("roomId").asText();
    assertThat(rooms(id, "/" + room + "?cityCode=JP-KYO").statusCode()).isEqualTo(200);
    assertThat(rooms(id, "/" + room + "?cityCode=JP-OSA").statusCode()).isEqualTo(404);
    assertThat(get("?city=Busan&country=KR").body()).contains("KR-PUS");
    var empty = get("?city=Abashiri&country=JP&cityCode=JP-AAA");
    assertThat(empty.statusCode()).isEqualTo(200);
    assertThat(empty.body()).contains("\"items\":[]");
    assertError(get("?city=Goseong-gun&country=KR"), 400, "VALIDATION_FAILED");
    assertError(get("?city=Busan&country=KR&cityCode=KR-SEL"), 400, "VALIDATION_FAILED");
  }

  @Test
  void suggestedNightHasDistinctSeoulStaysAndBookableRoomTypes() throws Exception {
    var today = java.time.LocalDate.now(java.time.ZoneId.of("Asia/Seoul"));
    String stay =
        "?city=Seoul&country=KR&cityCode=KR-SEL&checkInDate="
            + today.plusDays(1)
            + "&checkOutDate="
            + today.plusDays(2);
    var items = json.readTree(get(stay).body()).path("items");
    assertThat(items.size()).isEqualTo(10);
    assertThat(get(stay + "&categories=HOMESTAY&amenities=PETS_ALLOWED").body())
        .contains("Seoul Maple House")
        .doesNotContain("Seoul Garden Hotel");
    var three =
        json.readTree(get(stay + "&roomQuantity=3&categories=HOTEL").body()).path("items").get(0);
    assertThat(three.path("startingPricePerNight").asInt()).isEqualTo(74);
    assertThat(three.path("totalAvailableRooms").asInt()).isEqualTo(3);
    assertThat(get(stay + "&roomQuantity=4&categories=HOTEL").body()).contains("\"items\":[]");
  }

  @Test
  void deadlineMapsToUnavailable() throws Exception {
    var response = get("?city=Abiko&country=JP&cityCode=JP-AAB" + STAY);
    assertError(response, 503, "SEARCH_UNAVAILABLE");
    assertThat(response.body()).doesNotContain("Synthetic", "\"items\"");
  }

  @Test
  void aCursorContinuesTheSameSearchAndCannotBeReusedForChangedDatesOrFilters() throws Exception {
    String first = TOKYO + STAY + "&limit=1";
    var firstPage = json.readTree(get(first).body());
    assertThat(firstPage.path("hasMore").asBoolean()).isTrue();
    String cursor = "&cursor=" + firstPage.path("nextCursor").asText();
    var next = get(first + cursor);
    assertThat(next.statusCode()).isEqualTo(200);
    assertThat(next.body())
        .contains(FixtureDiscoveryApplication.ELIGIBLE_ID)
        .doesNotContain(FixtureDiscoveryApplication.SPLIT_ID);
    assertError(get(first.replace("2027-01-12", "2027-01-13") + cursor), 400, "VALIDATION_FAILED");
    assertError(get(first + "&amenities=KITCHEN" + cursor), 400, "VALIDATION_FAILED");
  }

  @Test
  void defaultPageLimitOffersAContinuationAndThenEndsTheFixtureResults() throws Exception {
    // A solo traveller can also use the ten single-bunk lodges.
    String solo = TOKYO + STAY.replace("adults=2", "adults=1");
    assertThat(json.readTree(get(TOKYO + STAY).body()).path("hasMore").asBoolean()).isFalse();
    var first = json.readTree(get(solo).body());
    assertThat(first.path("items").size()).isEqualTo(10);
    assertThat(first.path("hasMore").asBoolean()).isTrue();
    var next = json.readTree(get(solo + "&cursor=" + first.path("nextCursor").asText()).body());
    assertThat(next.path("items").size()).isEqualTo(10);
    assertThat(next.path("hasMore").asBoolean()).isFalse();
    assertThat(next.path("nextCursor").isNull()).isTrue();
  }

  @Test
  void sampleInventoryTracksWeekendNightsAndPreservesSoldOutDetails() throws Exception {
    String search = "?city=Yokohama&country=JP&cityCode=JP-CVZ&q=kUmO";
    String market = "?cityCode=JP-CVZ";
    String weekday = "&checkInDate=2027-01-14&checkOutDate=2027-01-15";
    String weekend = "&checkInDate=2027-01-14&checkOutDate=2027-01-16";
    var listing = json.readTree(get(search + weekday).body()).path("items").get(0);
    assertThat(listing.path("providerName").asText()).isEqualTo("Yokohama Kumo House");
    String id = listing.path("providerId").asText();
    var room = json.readTree(rooms(id, market + weekday).body()).path("rooms").get(0);
    assertThat(room.path("availableQuantity").asInt()).isEqualTo(1);
    assertThat(json.readTree(get(search + weekend).body()).path("items").isEmpty()).isTrue();
    assertThat(json.readTree(rooms(id, market + weekend).body()).path("rooms").isEmpty()).isTrue();
    assertThat(
            json.readTree(rooms(id, "/" + room.path("roomId").asText() + market + weekend).body())
                .path("availableQuantity")
                .asInt(-1))
        .isZero();
    assertError(rooms(id, "?cityCode=JP-CVY"), 404, "NOT_FOUND");
  }

  @Test
  void allFourAmenitiesMustBeOnOneRoom() throws Exception {
    var result =
        json.readTree(
            get("?city=Seoul&country=KR&cityCode=KR-SEL&roomTypes=DOUBLE_BED&amenities=KITCHEN&amenities=PETS_ALLOWED&amenities=FREE_WIFI&amenities=WASHING_MACHINE")
                .body());
    assertThat(result.path("items").size()).isEqualTo(2);
    assertThat(result.toString()).contains("Haneul Suites", "Bom Residence");
  }

  @Test
  void optionalRetryScenarioRecoversIndependentlyAtEveryStep() throws Exception {
    String query = "?city=Hakone&country=JP&cityCode=JP-AMX";
    assertError(get(query), 503, "SEARCH_UNAVAILABLE");
    var page = json.readTree(get(query).body());
    String next = query + "&cursor=" + page.path("nextCursor").asText();
    assertError(get(next), 503, "SEARCH_UNAVAILABLE");
    assertThat(get(next).statusCode()).isEqualTo(200);
    String id = page.path("items").get(0).path("providerId").asText();
    String market = "?cityCode=JP-AMX";
    assertError(rooms(id, market), 503, "SERVICE_UNAVAILABLE");
    var room = json.readTree(rooms(id, market).body()).path("rooms").get(0);
    String detail = "/" + room.path("roomId").asText() + market;
    assertError(rooms(id, detail), 503, "SERVICE_UNAVAILABLE");
    assertThat(json.readTree(rooms(id, detail).body())).isEqualTo(room);
  }

  @Test
  void sameProviderUsesDistinctBranchesAndRejectsRoomsFromAnotherMarket() throws Exception {
    String id = FixtureDiscoveryApplication.ELIGIBLE_ID;
    var tokyo = json.readTree(rooms(id, "?cityCode=JP-TYO").body()).path("rooms");
    var yokohama = json.readTree(rooms(id, "?cityCode=JP-CVZ").body()).path("rooms").get(0);
    assertThat(tokyo.get(0).path("branchId")).isNotEqualTo(tokyo.get(1).path("branchId"));
    assertThat(yokohama.path("branchAddress").asText()).contains("Yokohama");
    assertThat(yokohama.path("branchId")).isNotEqualTo(tokyo.get(0).path("branchId"));
    String detail = "/" + yokohama.path("roomId").asText();
    assertError(rooms(id, detail + "?cityCode=JP-TYO"), 404, "NOT_FOUND");
    assertThat(json.readTree(rooms(id, detail + "?cityCode=JP-CVZ").body())).isEqualTo(yokohama);
    assertError(
        rooms(id, "?cityCode=JP-TYO&branchId=" + yokohama.path("branchId").asText()),
        400,
        "VALIDATION_FAILED");
  }

  private void assertError(HttpResponse<String> response, int status, String code)
      throws Exception {
    assertThat(response.statusCode()).isEqualTo(status);
    var error = json.readTree(response.body());
    assertThat(error.path("code").asText()).isEqualTo(code);
    assertThat(error.path("traceId").asText()).isNotBlank();
  }

  private HttpResponse<String> get(String query) throws Exception {
    var request =
        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/providers/search" + query))
            .timeout(Duration.ofSeconds(5))
            .GET()
            .build();
    return client.send(request, HttpResponse.BodyHandlers.ofString());
  }

  @Test
  void undatedStockIsListedAndAStayUsesOnlyOneEligibleListing() throws Exception {
    var page = json.readTree(get(TOKYO + EXACT).body());
    var item = page.path("items").get(0);
    assertThat(item.path("stockBasis").asText()).isEqualTo("CATALOGUE");
    assertThat(item.path("listedRoomCount").asInt()).isEqualTo(4);
    assertThat(item.has("totalAvailableRooms")).isFalse();
    assertThat(json.readTree(get(TOKYO + EXACT).body())).isEqualTo(page);
    assertThat(
            json.readTree(get(TOKYO + "&q=Akasaka&roomQuantity=4").body()).path("items").isEmpty())
        .isTrue();
    var impossible = STAY.replace("adults=2&children=0", "adults=30&children=30");
    assertThat(json.readTree(get(TOKYO + impossible).body()).path("items").isEmpty()).isTrue();
    assertThat(
            json.readTree(get(TOKYO + EXACT + STAY.replace("children=0", "children=1")).body())
                .path("items")
                .isEmpty())
        .isTrue();
    assertThat(
            json.readTree(
                    get(TOKYO
                            + EXACT
                            + STAY.replace("children=0", "children=1")
                                .replace("roomQuantity=1", "roomQuantity=2"))
                        .body())
                .path("items")
                .isEmpty())
        .isFalse();
  }

  @Test
  void checkoutOnFridayDoesNotConsumeFridayNight() throws Exception {
    String thursday = TOKYO + "&q=Hikari&roomQuantity=2&checkInDate=2027-01-14&checkOutDate=";
    assertThat(json.readTree(get(thursday + "2027-01-15").body()).path("items").isEmpty())
        .isFalse();
    assertThat(json.readTree(get(thursday + "2027-01-16").body()).path("items").isEmpty()).isTrue();
  }

  @Test
  void invalidLocationAndExpiredCursorNeedDifferentRecovery() throws Exception {
    var cursor = json.readTree(get(TOKYO + "&cursor=stale").body()).path("details").get(0);
    assertThat(cursor.path("field").asText()).isEqualTo("cursor");
    assertThat(cursor.path("issue").asText()).isEqualTo("ERR_INVALID_CURSOR");
    var location =
        json.readTree(get(TOKYO.replace("Tokyo", "Kyoto")).body()).path("details").get(0);
    assertThat(location.path("field").asText()).isEqualTo("cityCode");
    assertThat(location.path("issue").asText()).isEqualTo("ERR_INVALID_LOCATION");
    assertThat(json.readTree(get(TOKYO + "&roomQuantity=0").body()).has("details")).isFalse();
  }

  @Test
  void malformedCursorDoesNotHideInvalidSearchCriteria() throws Exception {
    var wrongLocation = get(TOKYO.replace("country=JP", "country=KR") + "&cursor=");
    assertError(wrongLocation, 400, "VALIDATION_FAILED");
    var location = json.readTree(wrongLocation.body()).path("details").get(0);
    assertThat(location.path("field").asText()).isEqualTo("cityCode");
    assertThat(location.path("issue").asText()).isEqualTo("ERR_INVALID_LOCATION");

    var wrongFilter = get(TOKYO + "&roomTypes=UNKNOWN&cursor=");
    assertError(wrongFilter, 400, "VALIDATION_FAILED");
    assertThat(json.readTree(wrongFilter.body()).has("details")).isFalse();

    var cursorOnly = get(TOKYO + "&cursor=");
    assertError(cursorOnly, 400, "VALIDATION_FAILED");
    assertThat(json.readTree(cursorOnly.body()).path("details").get(0).path("issue").asText())
        .isEqualTo("ERR_INVALID_CURSOR");
  }
}
