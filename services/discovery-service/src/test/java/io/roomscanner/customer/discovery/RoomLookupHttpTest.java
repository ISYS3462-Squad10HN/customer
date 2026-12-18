package io.roomscanner.customer.discovery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.roomscanner.customer.discovery.application.RoomLookup.Basis;
import io.roomscanner.customer.discovery.application.RoomLookup.Catalogue;
import io.roomscanner.customer.discovery.application.RoomLookup.Detail;
import io.roomscanner.customer.discovery.application.RoomLookup.Discount;
import io.roomscanner.customer.discovery.application.RoomLookup.Listing;
import io.roomscanner.customer.discovery.application.RoomLookup.Room;
import io.roomscanner.customer.discovery.application.SearchProviders.Category;
import io.roomscanner.customer.discovery.application.SearchProviders.RoomType;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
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
  @LocalServerPort int port;
  private final JsonMapper json = new JsonMapper();
  private final HttpClient client = HttpClient.newHttpClient();

  private JsonNode get(String path, int status) throws Exception {
    var res =
        client.send(
            HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).GET().build(),
            HttpResponse.BodyHandlers.ofString());
    assertThat(res.statusCode()).as(res.body()).isEqualTo(status);
    assertThat(res.headers().firstValue("Cache-Control")).contains("no-store");
    var body = json.readTree(res.body());
    if (status != 200) assertThat(body.path("traceId").asText()).isNotBlank();
    return body;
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

  @ParameterizedTest
  @ValueSource(
      strings = {
        "",
        "?cityCode=VN-HAN",
        "?cityCode=JP-TYO&cityCode=JP-TYO",
        "?cityCode=JP-TYO&roomQuantity=0",
        "?cityCode=JP-TYO&checkInDate=bad",
        "?cityCode=JP-TYO&checkOutDate=2027-01-01",
        "?cityCode=JP-TYO&checkInDate=2027-01-02&checkOutDate=2027-01-01",
        "?cityCode=JP-TYO&owner=SQUAD-9"
      })
  void rejectsInvalidRequestBeforeLookup(String suffix) throws Exception {
    get(LIST + suffix, 400);
    get(DETAIL + MARKET + "&roomQuantity=1", 400);
    get(LIST + "/1-2-3-4-5" + MARKET, 400);
    verifyNoInteractions(catalogue);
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
