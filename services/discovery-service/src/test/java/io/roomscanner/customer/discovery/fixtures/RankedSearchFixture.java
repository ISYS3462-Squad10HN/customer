package io.roomscanner.customer.discovery.fixtures;

import static io.roomscanner.customer.discovery.application.SearchProviders.FULL_TEXT;

import io.roomscanner.customer.discovery.application.SearchProviders.Amenity;
import io.roomscanner.customer.discovery.application.SearchProviders.Category;
import io.roomscanner.customer.discovery.application.SearchProviders.FullText;
import io.roomscanner.customer.discovery.application.SearchProviders.InvalidSelection;
import io.roomscanner.customer.discovery.application.SearchProviders.InvalidSelection.Reason;
import io.roomscanner.customer.discovery.application.SearchProviders.Match;
import io.roomscanner.customer.discovery.application.SearchProviders.Page;
import io.roomscanner.customer.discovery.application.SearchProviders.Query;
import io.roomscanner.customer.discovery.application.SearchProviders.RankedReply;
import io.roomscanner.customer.discovery.application.SearchProviders.RoomType;
import io.roomscanner.customer.discovery.application.SearchProviders.Stay;
import io.roomscanner.customer.discovery.application.SearchProviders.StockBasis;
import io.roomscanner.customer.discovery.fixtures.FixtureDiscoveryApplication.Provider;
import io.roomscanner.customer.discovery.fixtures.FixtureDiscoveryApplication.Room;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeoutException;
import java.util.stream.Collectors;

/** Scripted Provider #117 replies for the local Customer #104 acceptance rehearsal. */
final class RankedSearchFixture implements FullText {
  private static final String TERMS = "SINGLE   Bed, Free Wi-Fi / WiFi Homestay single bed";
  private static final LocalDate ARRIVAL = LocalDate.of(2027, 1, 12);
  private static final LocalDate NIGHT_TWO = ARRIVAL.plusDays(1);
  private static final Set<Amenity> WIFI = Set.of(Amenity.FREE_WIFI);
  private static final Set<RoomType> TWIN = Set.of(RoomType.SINGLE_TWIN_BED);
  private static final Room A_TWIN = new Room(RoomType.SINGLE_TWIN_BED, WIFI, 2, 60);
  // Both the names and IDs sort differently from the scripted relevance order.
  private static final Provider A =
      new Provider(
          "00000000-0000-4000-8000-000000000103",
          "Ranked Zelkova Homestay",
          Category.HOMESTAY,
          List.of(A_TWIN));
  private static final Provider B =
      new Provider(
          "00000000-0000-4000-8000-000000000101",
          "Ranked Alder Hotel",
          Category.HOTEL,
          List.of(
              new Room(RoomType.SINGLE_TWIN_BED, Set.of(), 1, 55),
              new Room(RoomType.DOUBLE_BED, WIFI, 1, 75)));
  private static final Provider C =
      new Provider(
          "00000000-0000-4000-8000-000000000102",
          "Ranked Cedar Homestay",
          Category.HOMESTAY,
          List.of(new Room(RoomType.DOUBLE_BED, Set.of(), 2, 50)));
  private static final String AFTER_A = "ranked/A+2";
  private static final String AFTER_B = "ranked/B+3";

  @Override
  public RankedReply search(Query query) throws TimeoutException {
    if (!"JP-TYO".equals(query.cityCode()) || !"Tokyo".equals(query.city()))
      throw new InvalidSelection(Reason.LOCATION);
    boolean nightTwo = nightTwo(query.stay().checkOut());
    var expectedStay = new Stay(ARRIVAL, nightTwo ? NIGHT_TWO.plusDays(1) : NIGHT_TWO, 1, 2, 0);
    boolean filtered = query.roomTypes().equals(TWIN) && query.amenities().equals(WIFI);
    boolean textOnly = query.roomTypes().isEmpty() && query.amenities().isEmpty();
    boolean supported =
        expectedStay.equals(query.stay())
            && ((textOnly && query.categories().isEmpty())
                || (filtered
                    && (query.categories().isEmpty()
                        || query.categories().equals(Set.of(Category.HOMESTAY)))));
    String cursor = query.cursor();
    if (cursor != null
        && (!supported || filtered || nightTwo || !TERMS.equals(query.providerName())))
      throw new InvalidSelection(Reason.CURSOR);
    if (!supported) throw new IllegalArgumentException("Unexpected ranked rehearsal criteria");
    if ("Ranked fixture outage".equals(query.providerName()))
      throw new TimeoutException("Synthetic ranked Provider outage");
    if (!TERMS.equals(query.providerName()))
      throw new IllegalArgumentException("Unexpected ranked rehearsal terms");
    if (nightTwo) {
      if (!filtered) throw new IllegalArgumentException("Use explicit filters for the sellout");
      return new RankedReply(FULL_TEXT, new Page(List.of(), null));
    }
    if (filtered) return reply(A, null);
    // Serve at most one provider per page so the browser can use its ordinary Load more flow.
    String afterA = AFTER_A + "/" + query.limit();
    String afterB = AFTER_B + "/" + query.limit();
    if (cursor == null) return reply(A, afterA);
    if (cursor.equals(afterA)) return reply(B, afterB);
    if (cursor.equals(afterB)) return reply(C, null);
    throw new InvalidSelection(Reason.CURSOR);
  }

  static List<Provider> providers(LocalDate checkOut) {
    var a =
        nightTwo(checkOut)
            ? new Provider(
                A.id(), A.name(), A.category(), List.of(new Room(A_TWIN.type(), WIFI, 0, 60)))
            : A;
    return List.of(a, B, C);
  }

  static FixtureBranch branch(String providerId) {
    return new FixtureBranch(
        UUID.nameUUIDFromBytes((providerId + "/ranked-branch").getBytes(StandardCharsets.UTF_8)),
        null);
  }

  private static boolean nightTwo(LocalDate checkOut) {
    return NIGHT_TWO.plusDays(1).equals(checkOut);
  }

  private static RankedReply reply(Provider provider, String next) {
    var rooms = provider.rooms();
    var match =
        new Match(
            provider.id(),
            provider.name(),
            provider.category(),
            "Tokyo",
            "JP",
            "JP-TYO",
            rooms.stream().map(Room::type).collect(Collectors.toUnmodifiableSet()),
            rooms.stream()
                .flatMap(room -> room.amenities().stream())
                .collect(Collectors.toUnmodifiableSet()),
            StockBasis.STAY_AVAILABILITY,
            rooms.stream().mapToInt(Room::quantity).sum(),
            BigDecimal.valueOf(rooms.stream().mapToInt(Room::price).min().orElseThrow()));
    return new RankedReply(FULL_TEXT, new Page(List.of(match), next));
  }
}
