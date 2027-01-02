package io.roomscanner.customer.discovery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

import io.roomscanner.customer.discovery.application.ProviderRating;
import io.roomscanner.customer.discovery.application.RoomLookup.Basis;
import io.roomscanner.customer.discovery.application.RoomLookup.Room;
import io.roomscanner.customer.discovery.application.SearchProviders.Catalogue;
import io.roomscanner.customer.discovery.application.SearchProviders.Category;
import io.roomscanner.customer.discovery.application.SearchProviders.Match;
import io.roomscanner.customer.discovery.application.SearchProviders.Page;
import io.roomscanner.customer.discovery.application.SearchProviders.RoomType;
import io.roomscanner.customer.discovery.application.SearchProviders.StockBasis;
import io.roomscanner.customer.discovery.application.SharedCatalogue.*;
import io.roomscanner.customer.discovery.fixtures.FixtureDiscoveryApplication;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      FixtureDiscoveryApplication.NO_DATABASE,
      "discovery.pms.rating-projection-enabled=true"
    })
class PmsRatingProjectionHttpTest {
  private static final String OWNER = "SQUAD-9";
  private static final String REQUESTER = "SQUAD-10";
  private static final String CITY = "VN-HAN";
  private static final String SOURCE_TIME = "2027-01-01T01:30:00Z";
  private static final UUID PROVIDER = UUID.randomUUID();
  private static final UUID BRANCH = UUID.randomUUID();
  private static final UUID ROOM = UUID.randomUUID();
  private static final String HOTEL = "/providers/" + PROVIDER + "/rooms";
  private static final String SEARCH = "/providers/search?city=Hanoi&country=VN&cityCode=" + CITY;

  @MockitoBean Gateway gateway;
  @MockitoBean Catalogue localSearch;
  @LocalServerPort int port;

  @Test
  void publishesTheCombinedRatingOnSearchAndTheColdHotelButNotIndividualRooms() throws Exception {
    setSharedRating(new ProviderRating(new BigDecimal("4.5"), 40L, SOURCE_TIME, List.of()));
    var hotel = get(HOTEL + "?cityCode=" + CITY, 200);
    var room = hotel.path("rooms").get(0);
    assertThat(room.path("roomId").asString()).isEqualTo(ROOM.toString());
    assertThat(room.path("branchId").asString()).isEqualTo(BRANCH.toString());
    assertThat(room.has("rating")).isFalse();
    assertThat(hotel.path("rating").path("overallAverage").decimalValue())
        .isEqualByComparingTo("4.5");
    assertThat(hotel.path("rating").path("reviewCount").asLong()).isEqualTo(40);
    assertThat(hotel.path("rating").path("asOf").asString()).isEqualTo(SOURCE_TIME);
    verify(gateway, never()).search(any(), any(), any());

    var item = get(SEARCH, 200).path("items").get(0);
    assertThat(item.path("rating")).isEqualTo(hotel.path("rating"));
    assertThat(item.path("overallRating").decimalValue()).isEqualByComparingTo("4.5");
    assertThat(item.path("reviewCount").asLong()).isEqualTo(40);
    assertThat(get(HOTEL + "/" + ROOM + "?cityCode=" + CITY, 200).has("rating")).isFalse();
  }

  @Test
  void distinguishesMissingPartialVerifiedZeroAndLegacyRatingWithoutInventingScalars()
      throws Exception {
    setSharedRating(new ProviderRating(null, null, null, List.of(OWNER, REQUESTER)));
    var hotel = get(HOTEL + "?cityCode=" + CITY, 200);
    var rating = hotel.path("rating");
    assertThat(rating.get("overallAverage").isNull()).isTrue();
    assertThat(rating.get("reviewCount").isNull()).isTrue();
    assertThat(rating.get("asOf").isNull()).isTrue();
    assertThat(rating.path("missingSources").size()).isEqualTo(2);
    assertThat(get(SEARCH, 200).path("items").get(0).has("reviewCount")).isFalse();

    setSharedRating(new ProviderRating(null, 0L, SOURCE_TIME, List.of(OWNER)));
    var partial = get(SEARCH, 200).path("items").get(0);
    assertThat(partial.path("rating").path("reviewCount").asLong()).isZero();
    assertThat(partial.path("rating").path("missingSources").get(0).asString()).isEqualTo(OWNER);
    assertThat(partial.has("reviewCount")).isFalse();
    assertThat(partial.has("overallRating")).isFalse();

    setSharedRating(new ProviderRating(null, 0L, SOURCE_TIME, List.of()));
    var verifiedZero = get(SEARCH, 200).path("items").get(0);
    assertThat(verifiedZero.path("rating").get("overallAverage").isNull()).isTrue();
    assertThat(verifiedZero.path("reviewCount").asLong(-1)).isZero();

    setSharedRating(null);
    assertThat(get(HOTEL + "?cityCode=" + CITY, 200).has("rating")).isFalse();
    assertThat(get(SEARCH, 200).path("items").get(0).has("rating")).isFalse();
  }

  @Test
  void gatedPmsProjectionDoesNotChangeLocalInventoryOrWithdrawnProviderErrors() throws Exception {
    var local =
        match(
            "Tokyo",
            "JP",
            "JP-TYO",
            new ProviderRating(new BigDecimal("4.6"), 11L, SOURCE_TIME, List.of()));
    when(localSearch.findExact(any())).thenReturn(new Page(List.of(local), null));
    var item =
        get("/providers/search?city=Tokyo&country=JP&cityCode=JP-TYO", 200).path("items").get(0);
    assertThat(item.has("rating")).isFalse();
    verifyNoInteractions(gateway);

    when(gateway.cities(REQUESTER)).thenReturn(List.of(new Market(CITY, "Hanoi", OWNER)));
    when(gateway.provider(REQUESTER, CITY, PROVIDER)).thenReturn(Optional.empty());
    assertThat(get(HOTEL + "?cityCode=" + CITY, 404).has("rating")).isFalse();
    verify(gateway, never()).rooms(any());
  }

  private void setSharedRating(ProviderRating rating) throws Exception {
    when(gateway.cities(REQUESTER)).thenReturn(List.of(new Market(CITY, "Hanoi", OWNER)));
    when(gateway.provider(REQUESTER, CITY, PROVIDER))
        .thenReturn(
            Optional.of(
                new Provider(
                    OWNER,
                    PROVIDER,
                    CITY,
                    "Lotus",
                    Category.HOTEL,
                    List.of(new Branch(BRANCH, CITY)),
                    rating)));
    when(gateway.search(eq(REQUESTER), eq(Mode.ALL), any()))
        .thenReturn(
            new Batch<>(List.of(new Owned<>(OWNER, match("Hanoi", "VN", CITY, rating))), null));
    var room =
        new Room(
            ROOM,
            BRANCH,
            null,
            "Double",
            RoomType.DOUBLE_BED,
            Basis.CATALOGUE,
            3,
            BigDecimal.TEN,
            Set.of(),
            List.of(URI.create("https://example.org/cover")),
            null);
    when(gateway.rooms(any()))
        .thenReturn(Optional.of(new Batch<>(List.of(new Owned<>(OWNER, room)), null)));
  }

  private static Match match(String city, String country, String code, ProviderRating rating) {
    return new Match(
        PROVIDER.toString(),
        "Lotus",
        Category.HOTEL,
        city,
        country,
        code,
        Set.of(RoomType.DOUBLE_BED),
        Set.of(),
        StockBasis.CATALOGUE,
        3,
        BigDecimal.TEN,
        rating);
  }

  private JsonNode get(String path, int expected) throws Exception {
    try (var client = HttpClient.newHttpClient()) {
      var response =
          client.send(
              HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                  .timeout(Duration.ofSeconds(6))
                  .GET()
                  .build(),
              HttpResponse.BodyHandlers.ofString());
      assertThat(response.statusCode()).as(response.body()).isEqualTo(expected);
      assertThat(response.headers().firstValue("Cache-Control")).contains("no-store");
      return new JsonMapper().readTree(response.body());
    }
  }
}
