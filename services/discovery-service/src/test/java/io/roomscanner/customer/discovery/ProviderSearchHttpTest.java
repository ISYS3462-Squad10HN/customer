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
  void resolvesNewMarketsAndRejectsAmbiguousNames() throws Exception {
    var match =
        json.readTree(get("?city=Kyoto&country=JP&cityCode=JP-KYO").body()).path("items").get(0);
    assertThat(match.path("cityCode").asText()).isEqualTo("JP-KYO");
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

  private HttpResponse<String> get(String query) throws Exception {
    var request =
        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/providers/search" + query))
            .timeout(Duration.ofSeconds(5))
            .GET()
            .build();
    return client.send(request, HttpResponse.BodyHandlers.ofString());
  }
}
