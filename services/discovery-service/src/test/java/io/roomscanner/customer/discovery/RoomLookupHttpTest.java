package io.roomscanner.customer.discovery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.roomscanner.customer.discovery.application.ProviderRating;
import io.roomscanner.customer.discovery.application.RoomLookup.Basis;
import io.roomscanner.customer.discovery.application.RoomLookup.Catalogue;
import io.roomscanner.customer.discovery.application.RoomLookup.Detail;
import io.roomscanner.customer.discovery.application.RoomLookup.Discount;
import io.roomscanner.customer.discovery.application.RoomLookup.Listing;
import io.roomscanner.customer.discovery.application.RoomLookup.Room;
import io.roomscanner.customer.discovery.application.RoomLookup.Selection;
import io.roomscanner.customer.discovery.application.RoomLookup.UnavailableStay;
import io.roomscanner.customer.discovery.application.SearchProviders.Category;
import io.roomscanner.customer.discovery.application.SearchProviders.Match;
import io.roomscanner.customer.discovery.application.SearchProviders.Page;
import io.roomscanner.customer.discovery.application.SearchProviders.RoomType;
import io.roomscanner.customer.discovery.application.SearchProviders.StockBasis;
import io.roomscanner.customer.discovery.application.SharedCatalogue.*;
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
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties =
        "spring.autoconfigure.exclude=org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration")
class RoomLookupHttpTest {
  private static final UUID PROVIDER = UUID.randomUUID();
  private static final UUID ROOM = UUID.randomUUID();
  private static final String LIST = "/providers/" + PROVIDER + "/rooms";
  private static final String DETAIL = LIST + "/" + ROOM;
  private static final String MARKET = "?cityCode=JP-TYO";
  private static final String STAY = MARKET + "&checkInDate=2027-01-14&checkOutDate=2027-01-15";
  @MockitoBean Catalogue catalogue;
  @MockitoBean Gateway gateway;
  @LocalServerPort int port;
  private final JsonMapper json = new JsonMapper();
  private final HttpClient client = HttpClient.newHttpClient();

  @MockitoBean io.roomscanner.customer.discovery.application.SearchProviders.Catalogue localSearch;

  @Test
  void stockRoomRoutesRejectUnregisteredPpMarkets() throws Exception {
    get(LIST + "?cityCode=JP-ZZZ", 400);
    get(DETAIL + "?cityCode=KR-ZZZ", 400);
    verifyNoInteractions(catalogue, gateway);
  }

  @Test
  void registeredLocalEventLinkContinuesThroughExplicitSearchAndRoomRoutes() throws Exception {
    when(localSearch.findExact(any())).thenReturn(new Page(List.of(), null));
    when(catalogue.list(any())).thenReturn(Optional.empty());
    when(catalogue.detail(any(), eq(ROOM))).thenReturn(Optional.empty());
    for (String[] city :
        List.of(new String[] {"Osaka", "JP", "JP-OSA"}, new String[] {"Busan", "KR", "KR-PUS"})) {
      assertThat(
              get(
                      "/providers/search?city="
                          + city[0]
                          + "&country="
                          + city[1]
                          + "&cityCode="
                          + city[2],
                      200)
                  .path("items")
                  .isEmpty())
          .isTrue();
      get(LIST + "?cityCode=" + city[2], 404);
      get(DETAIL + "?cityCode=" + city[2], 404);
      verify(catalogue)
          .list(org.mockito.ArgumentMatchers.argThat(q -> city[2].equals(q.cityCode())));
      verify(catalogue)
          .detail(
              org.mockito.ArgumentMatchers.argThat(q -> city[2].equals(q.cityCode())), eq(ROOM));
    }
    verifyNoInteractions(gateway);
  }

  @Test
  void slowCatalogueDeadlineReturnsUnavailableAndRetryCompletes() throws Exception {
    var release = new CountDownLatch(1);
    var empty = new Page(List.of(), null);
    when(localSearch.findExact(any()))
        .thenAnswer(
            call -> {
              release.await(8, TimeUnit.SECONDS);
              return empty;
            })
        .thenReturn(empty);
    String path = "/providers/search?city=Tokyo&country=JP&cityCode=JP-TYO";
    try {
      var failure = get(path, 503);
      assertThat(failure.path("code").asText()).isEqualTo("SEARCH_UNAVAILABLE");
      assertThat(failure.has("items")).isFalse();
    } finally {
      release.countDown();
    }
    assertThat(get(path, 200).path("items").isEmpty()).isTrue();
    verifyNoInteractions(gateway);
  }

  @Test
  void rejectsWholeLocalPageForFractionalCentsButAllowsTrailingZeros() throws Exception {
    var valid = localPrice(PROVIDER, "58.000");
    var invalid = localPrice(ROOM, "58.001");
    when(localSearch.findExact(any()))
        .thenReturn(new Page(List.of(valid, invalid), null))
        .thenReturn(new Page(List.of(valid), null));

    String path = "/providers/search?city=Tokyo&country=JP&cityCode=JP-TYO";
    var error = get(path, 503);
    assertThat(error.path("code").asText()).isEqualTo("SEARCH_UNAVAILABLE");
    assertThat(error.has("items")).isFalse();
    var item = get(path, 200).path("items").get(0);
    assertThat(item.path("startingPricePerNight").decimalValue()).isEqualByComparingTo("58.00");
    verifyNoInteractions(gateway);
  }

  private static Match localPrice(UUID id, String price) {
    return new Match(
        id.toString(),
        "Tokyo Bay",
        Category.HOTEL,
        "Tokyo",
        "JP",
        "JP-TYO",
        Set.of(RoomType.DOUBLE_BED),
        Set.of(),
        StockBasis.CATALOGUE,
        4,
        new BigDecimal(price));
  }

  private JsonNode get(String path, int status) throws Exception {
    var res =
        client.send(
            HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(Duration.ofSeconds(9))
                .GET()
                .build(),
            HttpResponse.BodyHandlers.ofString());
    assertThat(res.statusCode()).as(res.body()).isEqualTo(status);
    assertThat(res.headers().firstValue("Cache-Control")).contains("no-store");
    var body = json.readTree(res.body());
    if (status != 200) assertThat(body.path("traceId").asText()).isNotBlank();
    return body;
  }

  @ParameterizedTest
  @CsvSource({
    "VN-HAN,Hanoi,SQUAD-9",
    "TH-BKK,Bangkok,SQUAD-9",
    "FR-PAR,Paris,SQUAD-4",
    "DE-BER,Berlin,SQUAD-4"
  })
  void resolvesAnUncachedDetailBeforeAnySearchOrList(String cityCode, String city, String owner)
      throws Exception {
    UUID branch = UUID.randomUUID();
    when(gateway.cities("SQUAD-10")).thenReturn(List.of(new Market(cityCode, city, owner)));
    var provider =
        new Provider(
            owner,
            PROVIDER,
            cityCode,
            "Fixture",
            Category.HOTEL,
            List.of(new Branch(branch, cityCode)),
            new ProviderRating(new BigDecimal("4.5"), 40L, "2027-01-01T01:30:00Z", List.of()));
    when(gateway.provider("SQUAD-10", cityCode, PROVIDER)).thenReturn(Optional.of(provider));
    var room =
        new Room(
            ROOM,
            branch,
            null,
            "Double",
            RoomType.DOUBLE_BED,
            Basis.CATALOGUE,
            3,
            BigDecimal.TEN,
            Set.of(),
            List.of(URI.create("https://example.org/cover")),
            null);
    var response = Optional.of(new Batch<>(List.of(new Owned<>(owner, room)), null));
    when(gateway.rooms(new Rooms("SQUAD-10", cityCode, PROVIDER, ROOM, 1, null)))
        .thenReturn(response);
    var cold = get(DETAIL + "?cityCode=" + cityCode, 200);
    assertThat(cold.path("roomId").asText()).isEqualTo(ROOM.toString());
    assertThat(cold.path("branchId").asText()).isEqualTo(branch.toString());
    assertThat(cold.path("listedQuantity").asInt()).isEqualTo(3);
    assertThat(cold.has("availableQuantity")).isFalse();
    assertThat(cold.has("branchAddress")).isFalse();
    assertThat(cold.path("stockBasis").asText()).isEqualTo("CATALOGUE");
    verifyNoInteractions(catalogue);
    verify(gateway, never()).search(any(), any(), any());
    when(gateway.rooms(new Rooms("SQUAD-10", cityCode, PROVIDER, null, 50, null)))
        .thenReturn(response);
    var listing = get(LIST + "?cityCode=" + cityCode, 200);
    assertThat(listing.path("rooms").get(0).path("roomId").asText()).isEqualTo(ROOM.toString());
    assertThat(listing.has("rating")).isFalse();
    assertThat(cold.has("rating")).isFalse();
    verifyNoInteractions(catalogue);
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void lastSharedListingWithdrawalIsNotAnInvalidRoomLink(boolean anotherCity) throws Exception {
    when(gateway.cities("SQUAD-10"))
        .thenReturn(anotherCity ? List.of(new Market("FR-PAR", "Paris", "SQUAD-4")) : List.of());
    get("/providers/search?city=Hanoi&country=VN&cityCode=VN-HAN", 400);
    get(LIST + "?cityCode=VN-HAN", 404);
    get(DETAIL + "?cityCode=VN-HAN", 404);
    verify(gateway, never()).provider(any(), any(), any());
    verify(gateway, never()).rooms(any());
    verifyNoInteractions(catalogue, localSearch);
  }

  @Test
  void remoteSearchChecksOwnerAndColdDetailWithoutLocalFallback() throws Exception {
    when(gateway.cities("SQUAD-10")).thenReturn(List.of(new Market("VN-HAN", "Hanoi", "SQUAD-9")));
    var row =
        new Match(
            PROVIDER.toString(),
            "Lotus",
            Category.HOTEL,
            "Hanoi",
            "VN",
            "VN-HAN",
            Set.of(RoomType.DOUBLE_BED),
            Set.of(),
            StockBasis.CATALOGUE,
            3,
            BigDecimal.TEN,
            new ProviderRating(new BigDecimal("4.5"), 40L, "2027-01-01T01:30:00Z", List.of()));
    var path = "/providers/search?city=Hanoi&country=VN&cityCode=VN-HAN";
    when(gateway.search(eq("SQUAD-10"), eq(Mode.ALL), any()))
        .thenReturn(new Batch<>(List.of(new Owned<>("SQUAD-9", row)), null))
        .thenReturn(new Batch<>(List.of(new Owned<>("SQUAD-4", row)), null))
        .thenReturn(new Batch<>(List.of(new Owned<>("SQUAD-9", row)), null));
    var item = get(path, 200).path("items").get(0);
    assertThat(item.path("sourceSquadId").asText()).isEqualTo("SQUAD-9");
    assertThat(item.path("listedRoomCount").asInt()).isEqualTo(3);
    assertThat(item.has("totalAvailableRooms")).isFalse();
    assertThat(item.has("rating")).isFalse();
    assertThat(item.has("overallRating")).isFalse();
    assertThat(item.has("reviewCount")).isFalse();
    get(path, 503);
    var resolved = get("/providers/search?city=Hanoi&country=VN", 200).path("items").get(0);
    assertThat(resolved).isEqualTo(item);
    get("/providers/search?city=Unknown&country=VN", 400);
    get("/providers/search?city=New%20York&country=US&cityCode=US-NYC", 400);
    UUID branch = UUID.randomUUID();
    when(gateway.provider("SQUAD-10", "VN-HAN", PROVIDER))
        .thenReturn(
            Optional.of(
                new Provider(
                    "SQUAD-9",
                    PROVIDER,
                    "VN-HAN",
                    "Lotus",
                    Category.HOTEL,
                    List.of(new Branch(branch, "VN-HAN")))));
    var room =
        new Room(
            ROOM,
            branch,
            null,
            "Double",
            RoomType.DOUBLE_BED,
            Basis.CATALOGUE,
            3,
            BigDecimal.TEN,
            Set.of(),
            List.of(URI.create("https://example.org/cover")),
            null);
    when(gateway.rooms(new Rooms("SQUAD-10", "VN-HAN", PROVIDER, ROOM, 1, null)))
        .thenReturn(Optional.of(new Batch<>(List.of(new Owned<>("SQUAD-9", room)), null)))
        .thenReturn(Optional.empty());
    assertThat(get(DETAIL + "?cityCode=VN-HAN", 200).path("listedQuantity").asInt()).isEqualTo(3);
    get(DETAIL + "?cityCode=VN-HAN", 404);
    verifyNoInteractions(catalogue);
  }

  @Test
  void localRoomListAndDetailRejectOverlongStaysBeforeLookup() throws Exception {
    var stay = "?cityCode=JP-TYO&checkInDate=2027-01-12&checkOutDate=2027-02-12";
    for (var path : List.of("/providers/" + PROVIDER + "/rooms", DETAIL)) {
      var failure = get(path + stay, 400);
      assertThat(failure.at("/details/0/issue").asText()).isEqualTo("STAY_TOO_LONG");
    }
    verifyNoInteractions(catalogue, gateway);
  }

  @Test
  void remoteRoomsAndColdDetailRejectBranchesOutsideTheProvider() throws Exception {
    when(gateway.cities("SQUAD-10")).thenReturn(List.of(new Market("VN-HAN", "Hanoi", "SQUAD-9")));
    when(gateway.provider("SQUAD-10", "VN-HAN", PROVIDER))
        .thenReturn(
            Optional.of(
                new Provider(
                    "SQUAD-9",
                    PROVIDER,
                    "VN-HAN",
                    "Lotus",
                    Category.HOTEL,
                    List.of(new Branch(UUID.randomUUID(), "VN-HAN")))));
    var room =
        new Room(
            ROOM,
            UUID.randomUUID(),
            "Private source detail",
            "Double",
            RoomType.DOUBLE_BED,
            Basis.CATALOGUE,
            3,
            BigDecimal.TEN,
            Set.of(),
            List.of(URI.create("https://example.org/cover")),
            null);
    when(gateway.rooms(any()))
        .thenReturn(Optional.of(new Batch<>(List.of(new Owned<>("SQUAD-9", room)), null)));
    for (String path : List.of(LIST, DETAIL)) {
      assertThat(get(path + "?cityCode=VN-HAN", 503).toString())
          .doesNotContain("Private source detail");
    }
    verifyNoInteractions(catalogue);
  }

  private Room room(Basis basis, int count, Discount policy) {
    return new Room(
        ROOM,
        null,
        null,
        "Twin",
        RoomType.SINGLE_TWIN_BED,
        basis,
        count,
        BigDecimal.valueOf(25),
        Set.of(),
        List.of(URI.create("https://cdn.roomscanner.local/rooms/twin.jpg")),
        policy);
  }

  private Listing listing(Room... rooms) {
    return new Listing("JP-TYO", PROVIDER, "Tokyo Hotel", Category.HOTEL, List.of(rooms));
  }

  @Test
  void listExposesOnlyListedQuantityAndFiltersBeforeReturning() throws Exception {
    var listed = room(Basis.CATALOGUE, 2, null);
    when(catalogue.list(any())).thenReturn(Optional.of(listing(listed)));
    var body = get(LIST + MARKET + "&roomQuantity=2", 200);
    assertThat(body.path("providerId").asText()).isEqualTo(PROVIDER.toString());
    var first = body.path("rooms").get(0);
    assertThat(first.path("listedQuantity").asInt()).isEqualTo(2);
    assertThat(first.has("availableQuantity")).isFalse();
    assertThat(first.has("branchAddress")).isFalse();
    assertThat(first.path("discountPolicy").isNull()).isTrue();
    assertThat(get(LIST + MARKET + "&roomQuantity=3", 200).path("rooms").isEmpty()).isTrue();
  }

  @Test
  void soldOutDetailKeepsTheRoomAndTheDatedPolicy() throws Exception {
    var sold = room(Basis.STAY_AVAILABILITY, 0, new Discount("member", "Winter", BigDecimal.TEN));
    when(catalogue.detail(any(), any()))
        .thenReturn(Optional.of(new Detail("JP-TYO", PROVIDER, sold)));
    var detail = get(DETAIL + STAY, 200);
    assertThat(detail.path("availableQuantity").asInt(-1)).isZero();
    assertThat(detail.has("listedQuantity")).isFalse();
    assertThat(detail.path("discountPolicy").path("eligibleMembership").asText())
        .isEqualTo("PREMIUM");
    get(DETAIL + MARKET, 503);
  }

  @Test
  void rejectsWrongMarketOrProviderAndNeverTriesAnotherSource() throws Exception {
    var room = room(Basis.CATALOGUE, 1, null);
    when(catalogue.detail(any(), any()))
        .thenReturn(Optional.of(new Detail("JP-TYO", PROVIDER, room)));
    get(DETAIL + "?cityCode=KR-SEL", 404);
    get(DETAIL.replace(PROVIDER.toString(), ROOM.toString()) + MARKET, 404);
    get(LIST + "/" + UUID.randomUUID() + MARKET, 404);
    when(catalogue.list(any())).thenReturn(Optional.of(listing(room)));
    get(LIST + "?cityCode=KR-SEL", 404);
  }

  @Test
  void malformedDetailIsUnavailableAndAnAbsentRoomIsStillNotFound() throws Exception {
    when(catalogue.detail(any(), any()))
        .thenReturn(Optional.of(new Detail("JP-TYO", PROVIDER, null)))
        .thenReturn(Optional.empty());
    assertThat(get(DETAIL + MARKET, 503).path("code").asText()).isEqualTo("SERVICE_UNAVAILABLE");
    assertThat(get(DETAIL + MARKET, 404).path("code").asText()).isEqualTo("NOT_FOUND");
  }

  @Test
  void missingAndTimeoutAreDistinct() throws Exception {
    when(catalogue.list(any()))
        .thenReturn(Optional.empty())
        .thenThrow(new TimeoutException("private details"));
    get(LIST + MARKET, 404);
    assertThat(get(LIST + MARKET, 503).toString()).doesNotContain("private details");
  }

  @Test
  void rejectsDuplicateRoomsConflictingAddressesAndInvalidDiscounts() throws Exception {
    var room = room(Basis.CATALOGUE, 2, null);
    var bad = room(Basis.CATALOGUE, 1, new Discount("x", "Bad", BigDecimal.ONE));
    var branch = UUID.randomUUID();
    var a =
        new Room(
            ROOM,
            branch,
            "A",
            "Twin",
            RoomType.SINGLE_TWIN_BED,
            Basis.CATALOGUE,
            2,
            BigDecimal.TEN,
            Set.of(),
            List.of(),
            null);
    var b =
        new Room(
            UUID.randomUUID(),
            branch,
            "B",
            "Double",
            RoomType.DOUBLE_BED,
            Basis.CATALOGUE,
            2,
            BigDecimal.TEN,
            Set.of(),
            List.of(),
            null);
    when(catalogue.list(any()))
        .thenReturn(Optional.of(listing(room, room)))
        .thenReturn(Optional.of(listing(a, b)))
        .thenReturn(Optional.of(listing(bad)))
        .thenReturn(Optional.of(listing(room(Basis.CATALOGUE, -1, null))));
    for (int i = 0; i < 4; i++) get(LIST + MARKET, 503);
  }

  private Room atBranch(UUID roomId, UUID branch, String address) {
    return new Room(
        roomId,
        branch,
        address,
        "Twin",
        RoomType.SINGLE_TWIN_BED,
        Basis.CATALOGUE,
        2,
        BigDecimal.TEN,
        Set.of(),
        List.of(),
        null);
  }

  @Test
  void validatesSameBranchAddressBeforeReturningAnyLocalListRows() throws Exception {
    var branch = UUID.randomUUID();
    var siblingId = UUID.randomUUID();
    var disclosed = atBranch(ROOM, branch, "Public address");
    var withheld = atBranch(siblingId, branch, null);
    when(catalogue.list(any()))
        .thenReturn(Optional.of(listing(disclosed, withheld)))
        .thenReturn(Optional.of(listing(withheld, disclosed)))
        .thenReturn(Optional.of(listing(atBranch(ROOM, branch, null), withheld)))
        .thenReturn(Optional.of(listing(disclosed, atBranch(siblingId, branch, "Public address"))))
        .thenReturn(
            Optional.of(
                listing(atBranch(ROOM, null, null), atBranch(siblingId, null, "Public address"))));
    assertThat(get(LIST + MARKET, 503).toString()).doesNotContain("Public address");
    get(LIST + MARKET, 503);
    var omitted = get(LIST + MARKET, 200).path("rooms");
    assertThat(omitted.size()).isEqualTo(2);
    assertThat(omitted.get(0).has("branchAddress")).isFalse();
    assertThat(omitted.get(1).has("branchAddress")).isFalse();
    var disclosedRooms = get(LIST + MARKET, 200).path("rooms");
    assertThat(disclosedRooms.get(1).path("branchAddress").asText()).isEqualTo("Public address");
    var legacy = get(LIST + MARKET, 200).path("rooms");
    assertThat(legacy.size()).isEqualTo(2);
    assertThat(legacy.get(0).has("branchId")).isFalse();
    assertThat(legacy.get(1).has("branchId")).isFalse();
  }

  @Test
  void rejectsBlankPublicAddressOnBothLocalRoomRoutes() throws Exception {
    var invalid = atBranch(ROOM, UUID.randomUUID(), "   ");
    when(catalogue.list(any())).thenReturn(Optional.of(listing(invalid)));
    when(catalogue.detail(any(), any()))
        .thenReturn(Optional.of(new Detail("JP-TYO", PROVIDER, invalid)));
    get(LIST + MARKET, 503);
    get(DETAIL + MARKET, 503);
  }

  @Test
  void legacyLookupsKeepPositiveListQuantityAndRejectUnsupportedParameters() throws Exception {
    when(catalogue.list(any())).thenReturn(Optional.of(listing(room(Basis.CATALOGUE, 2, null))));
    get(LIST + MARKET + "&roomQuantity=21", 200);
    for (String path : List.of(LIST, DETAIL)) {
      get(path + MARKET + "&children=0", 400);
    }
    get(LIST + MARKET + "&branchId=" + UUID.randomUUID(), 400);
  }

  @Test
  void detailIsShownOnlyForTheSelectedBranch() throws Exception {
    UUID branch = UUID.randomUUID();
    when(catalogue.detail(any(), any())).thenReturn(detailIn(branch));

    var found = get(DETAIL + STAY + "&branchId=" + branch, 200);
    assertThat(found.path("branchId").asText()).isEqualTo(branch.toString());

    var refused = get(DETAIL + STAY + "&branchId=" + UUID.randomUUID(), 404);
    assertThat(refused.path("code").asText()).isEqualTo("NOT_FOUND");
    // One lookup for each request: a mismatch is never retried without the branch.
    verify(catalogue, times(2)).detail(any(), eq(ROOM));
    verify(catalogue, never()).list(any());
  }

  @Test
  void roomWithoutABranchDoesNotProveTheSelectedOne() throws Exception {
    when(catalogue.detail(any(), any())).thenReturn(detailIn(null));
    get(DETAIL + STAY + "&branchId=" + UUID.randomUUID(), 404);
    get(DETAIL + STAY, 200);
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "not-a-uuid", "1-2-3-4-5"})
  void rejectsAMalformedBranchBeforeLookup(String branch) throws Exception {
    get(DETAIL + MARKET + "&branchId=" + branch, 400);
    verifyNoInteractions(catalogue);
  }

  @Test
  void rejectsARepeatedBranchBeforeLookup() throws Exception {
    String branch = "&branchId=" + UUID.randomUUID();
    get(DETAIL + MARKET + branch + branch, 400);
    verifyNoInteractions(catalogue);
  }

  private static Optional<Detail> detailIn(UUID branch) {
    return Optional.of(
        new Detail(
            "JP-TYO",
            PROVIDER,
            new Room(
                ROOM,
                branch,
                null,
                "Twin",
                RoomType.SINGLE_TWIN_BED,
                Basis.STAY_AVAILABILITY,
                2,
                BigDecimal.valueOf(25),
                Set.of(),
                List.of(),
                null)));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "",
        "?cityCode=VN-HA",
        "?cityCode=US-NYC",
        "?cityCode=JP-TYO&cityCode=JP-TYO",
        "?cityCode=JP-TYO&roomQuantity=0",
        "?cityCode=JP-TYO&checkInDate=bad",
        "?cityCode=JP-TYO&checkOutDate=2027-01-01",
        "?cityCode=JP-TYO&checkInDate=2027-01-02&checkOutDate=2027-01-01",
        "?cityCode=JP-TYO&owner=SQUAD-9"
      })
  void rejectsInvalidRequestBeforeLookup(String suffix) throws Exception {
    get(LIST + suffix, 400);
    get(DETAIL + MARKET + "&roomQuantity=21", 400);
    get(LIST + "/1-2-3-4-5" + MARKET, 400);
    verifyNoInteractions(catalogue, gateway);
  }

  @Test
  void partyAndQuantityAreValidatedAndBoundBeforeOwnerLookup() throws Exception {
    get(LIST + MARKET + "&children=1", 400);
    get(DETAIL + MARKET + "&adults=31", 400);
    get(DETAIL + MARKET + "&adults=1&children=0&roomQuantity=2", 400);
    verifyNoInteractions(catalogue, gateway);
    var branch = UUID.randomUUID();
    var selection = new Selection("JP-TYO", PROVIDER, null, null, 1, true, 2, 1, branch);
    when(catalogue.detail(selection, ROOM)).thenThrow(new UnavailableStay());
    var reply =
        get(DETAIL + MARKET + "&roomQuantity=1&adults=2&children=1&branchId=" + branch, 422);
    assertThat(reply.path("code").asText()).isEqualTo("ROOM_UNAVAILABLE");
    verify(catalogue).detail(selection, ROOM);
    verifyNoInteractions(gateway);
  }

  @ParameterizedTest
  @CsvSource({"12.345,503", "12.340,200", "0.00,200", "-0.01,503"})
  void bothRoomRoutesRequireWholeCents(BigDecimal price, int status) throws Exception {
    var item =
        new Room(
            ROOM,
            null,
            null,
            "Twin",
            RoomType.SINGLE_TWIN_BED,
            Basis.CATALOGUE,
            1,
            price,
            Set.of(),
            List.of(),
            null);
    when(catalogue.list(any())).thenReturn(Optional.of(listing(item)));
    when(catalogue.detail(any(), any()))
        .thenReturn(Optional.of(new Detail("JP-TYO", PROVIDER, item)));
    var list = get(LIST + MARKET, status);
    var detail = get(DETAIL + MARKET, status);
    if (status == 200) {
      assertThat(new BigDecimal(list.path("rooms").get(0).path("pricePerNight").asText()))
          .isEqualByComparingTo(price);
      assertThat(new BigDecimal(detail.path("pricePerNight").asText())).isEqualByComparingTo(price);
    } else {
      assertThat(list.path("code").asText()).isEqualTo("SERVICE_UNAVAILABLE");
      assertThat(detail.path("code").asText()).isEqualTo("SERVICE_UNAVAILABLE");
    }
  }
}
