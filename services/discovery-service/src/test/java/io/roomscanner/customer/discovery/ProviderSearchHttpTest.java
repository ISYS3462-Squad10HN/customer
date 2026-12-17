package io.roomscanner.customer.discovery;

import static org.assertj.core.api.Assertions.assertThat;

import io.roomscanner.customer.discovery.fixtures.FixtureDiscoveryApplication;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {FixtureDiscoveryApplication.NO_DATABASE, "fixture.outage-market=JP-AAB"})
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
    assertThat(page.path("nextCursor").isNull()).isTrue();
    assertThat(page.path("hasMore").asBoolean()).isFalse();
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
    assertThat(results.size()).isEqualTo(4);
    for (var result : results) {
      String id = result.path("providerId").asText();
      String market = "?cityCode=KR-SEL" + dates;
      var list = json.readTree(rooms(id, market).body());
      assertThat(list.path("providerName")).isEqualTo(result.path("providerName"));
      assertThat(list.path("category")).isEqualTo(result.path("category"));
      var room = list.path("rooms").get(0);
      String roomId = room.path("roomId").asText();
      String branchId = room.path("branchId").asText();
      assertThat(room.path("availableQuantity").asInt()).isPositive();
      assertThat(
              json.readTree(
                  rooms(id, "/" + roomId + "?branchId=" + branchId + "&cityCode=KR-SEL" + dates)
                      .body()))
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
    assertThat(room.path("branchId").asText()).isNotBlank();
    assertThat(room.has("images")).isTrue();
    assertThat(room.has("discountPolicy")).isTrue();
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
    assertThat(rooms(provider, "?cityCode=JP-TYO&adults=31").statusCode()).isEqualTo(400);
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
    String branchId = selected.path("branchId").asText();
    var detail = rooms(provider, roomPath + "?branchId=" + branchId + "&cityCode=JP-TYO" + dates);
    assertThat(detail.statusCode()).isEqualTo(200);
    assertThat(detail.headers().firstValue("Cache-Control")).contains("no-store");
    assertThat(json.readTree(detail.body())).isEqualTo(selected);
    var legacy = json.readTree(rooms(provider, roomPath + market + dates).body());
    assertThat(legacy.path("branchId").asText()).isEqualTo(branchId);
    assertError(
        rooms(
            FixtureDiscoveryApplication.ELIGIBLE_ID,
            roomPath + "?branchId=" + branchId + "&cityCode=JP-TYO"),
        404,
        "NOT_FOUND");
    assertError(
        rooms(provider, roomPath + "?branchId=" + branchId + "&cityCode=KR-SEL" + dates),
        404,
        "NOT_FOUND");
    assertError(rooms(provider, roomPath), 400, "VALIDATION_FAILED");
    assertThat(
            rooms(
                    provider,
                    roomPath
                        + "?branchId="
                        + branchId
                        + "&cityCode=JP-TYO"
                        + dates
                        + "&roomQuantity=3")
                .statusCode())
        .isEqualTo(200);
    assertError(
        rooms(
            provider,
            roomPath + "?branchId=" + branchId + "&cityCode=JP-TYO" + dates + "&adults=31"),
        400,
        "VALIDATION_FAILED");
    assertError(
        rooms(
            provider,
            roomPath + "?branchId=01a1f640-bc00-7b4d-8541-4c11297f4951" + "&cityCode=JP-TYO"),
        404,
        "NOT_FOUND");
    assertError(rooms(provider, "/malformed" + market), 400, "VALIDATION_FAILED");
  }

  @Test
  void fixtureSeparatesBranchesAndFiltersRoomsByTheRequestedParty() throws Exception {
    String provider = FixtureDiscoveryApplication.SPLIT_ID;
    var rooms = json.readTree(rooms(provider, "?cityCode=JP-TYO").body()).path("rooms");
    assertThat(rooms.size()).isEqualTo(2);
    assertThat(rooms.get(0).path("branchId").asText())
        .isNotEqualTo(rooms.get(1).path("branchId").asText());
    assertThat(
            List.of(
                rooms.get(0).path("branchAddress").asText(),
                rooms.get(1).path("branchAddress").asText()))
        .contains("Akasaka East, Tokyo");
    assertThat(
            rooms.get(0).path("branchAddress").isNull()
                ^ rooms.get(1).path("branchAddress").isNull())
        .isTrue();

    var oversizedParty =
        json.readTree(
            get("?city=Tokyo&country=JP&cityCode=JP-TYO&roomQuantity=1&adults=30&children=30")
                .body());
    assertThat(oversizedParty.path("items")).isEmpty();

    var selected = rooms.get(0);
    String detailPath = "/" + selected.path("roomId").asText();
    String query =
        "?branchId="
            + selected.path("branchId").asText()
            + "&cityCode=JP-TYO&checkInDate=2027-01-12&checkOutDate=2027-01-15"
            + "&roomQuantity=1&adults=30&children=30";
    var detail = json.readTree(rooms(provider, detailPath + query).body());
    assertThat(detail.path("availableQuantity").asInt()).isZero();
  }

  @Test
  void roomDetailDistinguishesExpiredAvailabilityAndCatalogueStock() throws Exception {
    String provider = FixtureDiscoveryApplication.SPLIT_ID;
    String market = "?cityCode=JP-TYO";
    var list = json.readTree(rooms(provider, market).body());
    var selected = list.path("rooms").get(0);
    String roomPath = "/" + selected.path("roomId").asText();
    String branchId = selected.path("branchId").asText();
    String detailQuery = "?branchId=" + branchId + "&cityCode=JP-TYO";
    var catalogue = rooms(provider, roomPath + detailQuery);
    assertThat(catalogue.statusCode()).isEqualTo(200);
    assertThat(json.readTree(catalogue.body())).isEqualTo(selected);
    var changedStay =
        rooms(provider, roomPath + detailQuery + "&checkInDate=2099-02-02&checkOutDate=2099-02-04");
    assertThat(changedStay.statusCode()).isEqualTo(200);
    var stale = json.readTree(changedStay.body());
    assertThat(stale.path("roomId").asText()).isEqualTo(selected.path("roomId").asText());
    assertThat(stale.path("stockBasis").asText()).isEqualTo("STAY_AVAILABILITY");
    assertThat(stale.path("availableQuantity").asInt()).isZero();
    assertError(
        rooms(
            "01a1f640-bc00-7cf6-bcad-121d5cd73072",
            roomPath
                + "?branchId="
                + UUID.nameUUIDFromBytes(
                        "01a1f640-bc00-7cf6-bcad-121d5cd73072/main"
                            .getBytes(StandardCharsets.UTF_8))
                    .toString()
                + "&cityCode=KR-SEL"),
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
  void rejectsAnUnconfiguredMarketAndResolvesAnOmittedCode() throws Exception {
    assertError(get("?city=Kyoto&country=JP&cityCode=JP-TYO"), 400, "VALIDATION_FAILED");
    assertThat(get("?city=Tokyo&country=JP" + EXACT).body())
        .contains(FixtureDiscoveryApplication.ELIGIBLE_ID);
  }

  @Test
  void distinguishesInvalidCursorAndLocationFromOtherValidationErrors() throws Exception {
    assertErrorDetail(get(TOKYO + "&cursor=invalid"), "cursor", "ERR_INVALID_CURSOR");
    assertErrorDetail(
        get("?city=Seoul&country=KR&cityCode=JP-TYO"), "cityCode", "ERR_INVALID_LOCATION");
    var other = json.readTree(get(TOKYO + "&adults=abc").body());
    assertThat(other.path("details").isArray()).isTrue();
    assertThat(other.path("details")).isEmpty();
  }

  @Test
  void resolvesNewMarketsAndScopesRoomLinksToTheOriginalCity() throws Exception {
    var match =
        json.readTree(get("?city=Kyoto&country=JP&cityCode=JP-KYO").body()).path("items").get(0);
    assertThat(match.path("cityCode").asText()).isEqualTo("JP-KYO");
    var id = match.path("providerId").asText();
    var list = rooms(id, "?cityCode=JP-KYO");
    var room = json.readTree(list.body()).path("rooms").get(0).path("roomId").asText();
    var branchId = json.readTree(list.body()).path("rooms").get(0).path("branchId").asText();
    assertThat(rooms(id, "/" + room + "?branchId=" + branchId + "&cityCode=JP-KYO").statusCode())
        .isEqualTo(200);
    assertThat(rooms(id, "/" + room + "?branchId=" + branchId + "&cityCode=JP-OSA").statusCode())
        .isEqualTo(404);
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
    assertThat(items.size()).isEqualTo(4);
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
    var first = json.readTree(get(TOKYO + STAY).body());
    assertThat(first.path("items").size()).isEqualTo(10);
    assertThat(first.path("hasMore").asBoolean()).isTrue();
    var next =
        json.readTree(get(TOKYO + STAY + "&cursor=" + first.path("nextCursor").asText()).body());
    assertThat(next.path("items").size()).isEqualTo(2);
    assertThat(next.path("hasMore").asBoolean()).isFalse();
    assertThat(next.path("nextCursor").isNull()).isTrue();
  }

  private void assertError(HttpResponse<String> response, int status, String code)
      throws Exception {
    assertThat(response.statusCode()).isEqualTo(status);
    var error = json.readTree(response.body());
    assertThat(error.path("code").asText()).isEqualTo(code);
    assertThat(error.path("traceId").asText()).isNotBlank();
  }

  private void assertErrorDetail(HttpResponse<String> response, String field, String issue)
      throws Exception {
    assertError(response, 400, "VALIDATION_FAILED");
    var details = json.readTree(response.body()).path("details");
    assertThat(details).hasSize(1);
    assertThat(details.get(0).path("field").asText()).isEqualTo(field);
    assertThat(details.get(0).path("issue").asText()).isEqualTo(issue);
  }

  private HttpResponse<String> get(String query) throws Exception {
    var request =
        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/providers/search" + query))
            .timeout(Duration.ofSeconds(5))
            .GET()
            .build();
    return client.send(request, HttpResponse.BodyHandlers.ofString());
  }
}
