package io.roomscanner.customer.discovery.fixtures;

import io.roomscanner.customer.discovery.DiscoveryServiceApplication;
import io.roomscanner.customer.discovery.application.SearchProviders.Amenity;
import io.roomscanner.customer.discovery.application.SearchProviders.Catalogue;
import io.roomscanner.customer.discovery.application.SearchProviders.Category;
import io.roomscanner.customer.discovery.application.SearchProviders.InvalidSelection;
import io.roomscanner.customer.discovery.application.SearchProviders.InvalidSelection.Reason;
import io.roomscanner.customer.discovery.application.SearchProviders.Match;
import io.roomscanner.customer.discovery.application.SearchProviders.Page;
import io.roomscanner.customer.discovery.application.SearchProviders.Query;
import io.roomscanner.customer.discovery.application.SearchProviders.RoomType;
import io.roomscanner.customer.discovery.application.SearchProviders.StockBasis;
import io.roomscanner.customer.discovery.application.SharedCatalogue;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeoutException;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.web.servlet.function.RequestPredicate;
import org.springframework.web.servlet.function.RouterFunction;
import org.springframework.web.servlet.function.RouterFunctions;
import org.springframework.web.servlet.function.ServerResponse;

/** Synthetic catalogue on the test classpath. Run it explicitly with spring-boot:test-run. */
@TestConfiguration(proxyBeanMethods = false)
@Import({FixtureProviderPortalConfiguration.class, FixturePmsConfiguration.class})
public class FixtureDiscoveryApplication {
  public static final String NO_DATABASE =
      "spring.autoconfigure.exclude=org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration";

  public static final String ELIGIBLE_ID = "01a1f640-bc00-7cf6-bcad-121d5cd73070";
  public static final String SPLIT_ID = "01a1f640-bc00-7cf6-bcad-121d5cd73071";

  private static final List<String> LODGES =
      List.of(
          "Aoyama House",
          "Asakusa Lodge",
          "Ebisu Terrace",
          "Ginza Central",
          "Kanda House",
          "Meguro House",
          "Nippori Inn",
          "Shibuya Loft",
          "Ueno Lodge",
          "Yanaka House");

  private static final List<Provider> TOKYO =
      Stream.concat(
              Stream.of(
                  new Provider(
                      SPLIT_ID,
                      "Tokyo Akasaka Hotel",
                      Category.HOTEL,
                      List.of(
                          new Room(RoomType.DOUBLE_BED, Set.of(Amenity.FREE_WIFI), 2, 45),
                          new Room(RoomType.SINGLE_TWIN_BED, Set.of(Amenity.KITCHEN), 3, 25))),
                  new Provider(
                      ELIGIBLE_ID,
                      "Tokyo Bay Hotel",
                      Category.HOTEL,
                      List.of(
                          new Room(
                              RoomType.DOUBLE_BED,
                              Set.of(Amenity.FREE_WIFI, Amenity.KITCHEN),
                              4,
                              58),
                          new Room(RoomType.SINGLE_TWIN_BED, Set.of(Amenity.FREE_WIFI), 7, 15)))),
              IntStream.rangeClosed(1, LODGES.size())
                  .mapToObj(
                      number ->
                          new Provider(
                              new UUID(0, number).toString(),
                              "Tokyo " + LODGES.get(number - 1),
                              Category.MOTEL_HOSTEL,
                              List.of(
                                  new Room(
                                      RoomType.BUNK_BED,
                                      Set.of(Amenity.FREE_WIFI),
                                      5,
                                      30 + number)))))
          .toList();

  public static void main(String[] args) {
    new SpringApplicationBuilder(
            DiscoveryServiceApplication.class, FixtureDiscoveryApplication.class)
        .properties(NO_DATABASE, "server.address=127.0.0.1")
        .run(args);
  }

  // With Kafka on, Discovery must reach the same data through its real adapter instead.
  @Bean
  @ConditionalOnProperty(
      name = "discovery.catalogue.enabled",
      havingValue = "false",
      matchIfMissing = true)
  Catalogue fixtureCatalogue(
      @Value("${fixture.outage-market:}") String outageMarket,
      @Value("${fixture.retry-market:}") String retryMarket) {
    return syntheticCatalogue(outageMarket, retryMarket);
  }

  static Catalogue syntheticCatalogue(String outageMarket, String retryMarket) {
    var failed = java.util.concurrent.ConcurrentHashMap.<Boolean>newKeySet();
    return query -> {
      var code = FixtureMarkets.resolve(query).code();
      if (code.equals(outageMarket)
          || (code.equals(retryMarket) && failed.add(query.cursor() != null))) {
        throw new TimeoutException("Synthetic catalogue outage");
      }
      return findExact(query);
    };
  }

  @Bean
  @ConditionalOnProperty(
      name = "discovery.catalogue.rooms",
      havingValue = "false",
      matchIfMissing = true)
  RouterFunction<ServerResponse> fixtureProviderRooms(
      @Value("${fixture.retry-market:}") String retryMarket,
      @Value("${fixture.outage-market:}") String outageMarket) {
    var failed = java.util.concurrent.ConcurrentHashMap.<Boolean>newKeySet();
    // Rooms in a partner city come from the PMS, through Discovery's own endpoint.
    RequestPredicate ownCity =
        request -> SharedCatalogue.owner(request.params().getFirst("cityCode")) == null;
    return RouterFunctions.route()
        .GET(
            "/providers/{providerId}/rooms",
            ownCity,
            request -> FixtureRoomList.list(request, outageMarket))
        .GET(
            "/providers/{providerId}/rooms/{roomId}",
            ownCity,
            request -> FixtureRoomList.detail(request, outageMarket))
        .filter(
            (request, next) ->
                !retryMarket.isBlank()
                        && retryMarket.equals(request.params().getFirst("cityCode"))
                        && failed.add(request.pathVariables().containsKey("roomId"))
                    ? FixtureRoomList.unavailable()
                    : next.handle(request))
        .build();
  }

  public static Page findExact(Query query) throws TimeoutException {
    return find(query, Mode.EXACT);
  }

  /** The contract's older search without a match mode: one matching criterion is enough. */
  static Page findAny(Query query) {
    return find(query, Mode.ANY_CRITERION);
  }

  private enum Mode {
    EXACT,
    ANY_CRITERION
  }

  private static Page find(Query query, Mode mode) {
    var market = FixtureMarkets.resolve(query);
    var matching =
        withinFixtureWindow(query.stay().checkIn(), query.stay().checkOut())
            ? switch (mode) {
              case EXACT -> matchingProviders(query, market);
              case ANY_CRITERION -> providersWithAnyCriterion(query, market);
            }
            : List.<Match>of();

    // Fixture-only cursors identify the preceding page boundary under the same mode and criteria.
    int start = 0;
    if (query.cursor() != null) {
      for (int offset = query.limit(); offset < matching.size(); offset += query.limit()) {
        if (query.cursor().equals(cursor(mode, market, query, offset))) start = offset;
      }
      if (start == 0) throw new InvalidSelection(Reason.CURSOR);
    }
    int end = Math.min(start + query.limit(), matching.size());
    return new Page(
        matching.subList(start, end),
        end < matching.size() ? cursor(mode, market, query, end) : null);
  }

  static List<Provider> providers(FixtureMarkets market, LocalDate arrival, LocalDate departure) {
    int base = market.basePrice();
    if (base == 0) return List.of();
    // A Friday or Saturday night reduces the inventory for the whole stay. Checkout is exclusive.
    boolean weekend =
        arrival != null
            && arrival
                .datesUntil(departure)
                .limit(7)
                .anyMatch(
                    day ->
                        day.getDayOfWeek() == DayOfWeek.FRIDAY
                            || day.getDayOfWeek() == DayOfWeek.SATURDAY);
    var stays = new java.util.ArrayList<>(originals(market));
    boolean japan = market.code().startsWith("JP-");
    int available = weekend ? 1 : 2;
    var equipped = Set.of(Amenity.FREE_WIFI, Amenity.KITCHEN);
    var laundry = Set.of(Amenity.PETS_ALLOWED, Amenity.WASHING_MACHINE);
    var pets = Set.of(Amenity.PETS_ALLOWED, Amenity.KITCHEN);
    var all = Set.of(Amenity.values());
    var wifiLaundry = Set.of(Amenity.FREE_WIFI, Amenity.WASHING_MACHINE);
    // Stable keys keep deep links independent of the order of these examples.
    stays.add(
        sample(
            market,
            "0",
            japan ? "Hikari Suites" : "Haneul Suites",
            Category.HOTEL,
            new Room(RoomType.SINGLE_TWIN_BED, equipped, available, base + 21),
            new Room(RoomType.DOUBLE_BED, all, available, base + 36)));
    stays.add(
        sample(
            market,
            "1",
            japan ? "Kumo House" : "Dalsoop House",
            Category.HOMESTAY,
            new Room(RoomType.DOUBLE_BED, pets, weekend ? 0 : 1, base + 33)));
    stays.add(
        sample(
            market,
            "2",
            japan ? "Mori Retreat" : "Sori Retreat",
            Category.RESORT,
            new Room(RoomType.SINGLE_TWIN_BED, equipped, available, base + 77),
            new Room(RoomType.DOUBLE_BED, equipped, available, base + 92)));
    stays.add(
        sample(
            market,
            "3",
            japan ? "Nami Hostel" : "Nabi Hostel",
            Category.MOTEL_HOSTEL,
            new Room(RoomType.BUNK_BED, wifiLaundry, weekend ? 3 : 10, base - 3),
            new Room(RoomType.SINGLE_TWIN_BED, laundry, available, base + 6)));
    stays.add(
        sample(
            market,
            "4",
            japan ? "Sora Inn" : "Boram Inn",
            Category.HOTEL,
            new Room(RoomType.SINGLE_TWIN_BED, equipped, available, base + 33),
            new Room(RoomType.DOUBLE_BED, wifiLaundry, available, base + 48)));
    stays.add(
        sample(
            market,
            "5",
            japan ? "Tsubaki Villa" : "Haebit Villa",
            Category.RESORT,
            new Room(RoomType.SINGLE_TWIN_BED, laundry, available, base + 86),
            new Room(RoomType.DOUBLE_BED, pets, available, base + 101)));
    stays.add(
        sample(
            market,
            "6",
            japan ? "Kiri Guesthouse" : "Nuri Guesthouse",
            Category.MOTEL_HOSTEL,
            new Room(RoomType.BUNK_BED, wifiLaundry, weekend ? 3 : 10, base + 6),
            new Room(RoomType.SINGLE_TWIN_BED, equipped, available, base + 15),
            new Room(RoomType.DOUBLE_BED, equipped, available, base + 30)));
    stays.add(
        sample(
            market,
            "7",
            japan ? "Aoi Residence" : "Bom Residence",
            Category.HOMESTAY,
            new Room(RoomType.SINGLE_TWIN_BED, laundry, available, base + 36),
            new Room(RoomType.DOUBLE_BED, all, available, base + 51)));
    // One chain operates in two markets. Provider identity alone cannot locate a room.
    if (market.code().equals("JP-CVZ"))
      stays.add(
          new Provider(
              ELIGIBLE_ID,
              "Tokyo Bay Hotel",
              Category.HOTEL,
              List.of(new Room(RoomType.DOUBLE_BED, equipped, 3, 84))));
    return stays;
  }

  private static Provider sample(
      FixtureMarkets market, String key, String name, Category category, Room... rooms) {
    return new Provider(
        providerId(market.code() + "/stay/" + key),
        market.city() + " " + name,
        category,
        List.of(rooms));
  }

  private static List<Provider> originals(FixtureMarkets market) {
    if (market.code().equals("JP-TYO")) return TOKYO;
    int base = market.basePrice();
    if (base == 0) return List.of();
    String city = market.city();
    return List.of(
        new Provider(
            providerId(market.code()),
            city + " Garden Hotel",
            Category.HOTEL,
            List.of(
                new Room(
                    RoomType.DOUBLE_BED, Set.of(Amenity.FREE_WIFI, Amenity.KITCHEN), 3, base + 16),
                new Room(RoomType.SINGLE_TWIN_BED, Set.of(Amenity.FREE_WIFI), 2, base))),
        new Provider(
            providerId(market.code() + "/house"),
            city + " Maple House",
            Category.HOMESTAY,
            List.of(
                new Room(
                    RoomType.DOUBLE_BED,
                    Set.of(Amenity.KITCHEN, Amenity.WASHING_MACHINE, Amenity.PETS_ALLOWED),
                    1,
                    base + 8))),
        new Provider(
            providerId(market.code() + "/lodge"),
            city + " Station Lodge",
            Category.MOTEL_HOSTEL,
            List.of(
                new Room(
                    RoomType.BUNK_BED,
                    Set.of(Amenity.FREE_WIFI, Amenity.WASHING_MACHINE),
                    6,
                    base - 18))),
        new Provider(
            providerId(market.code() + "/resort"),
            city + " Terrace Resort",
            Category.RESORT,
            List.of(
                new Room(
                    RoomType.DOUBLE_BED,
                    Set.of(Amenity.FREE_WIFI, Amenity.PETS_ALLOWED),
                    2,
                    base + 54))));
  }

  private static String providerId(String key) {
    return UUID.nameUUIDFromBytes(key.getBytes(StandardCharsets.UTF_8)).toString();
  }

  private static List<Match> providersWithAnyCriterion(Query query, FixtureMarkets market) {
    var stayOnly =
        new Query(
            query.city(),
            query.country(),
            query.cityCode(),
            null,
            Set.of(),
            Set.of(),
            Set.of(),
            query.limit(),
            query.stay(),
            null);
    return matchingProviders(stayOnly, market).stream()
        .filter(match -> meetsAnyCriterion(query, match))
        .toList();
  }

  private static boolean meetsAnyCriterion(Query query, Match match) {
    String term = searchTerm(query);
    boolean hasTerm = !term.isEmpty();
    if (!hasTerm
        && query.categories().isEmpty()
        && query.roomTypes().isEmpty()
        && query.amenities().isEmpty()) return true;
    return query.categories().contains(match.category())
        || query.roomTypes().stream().anyMatch(match.roomTypes()::contains)
        || query.amenities().stream().anyMatch(match.amenities()::contains)
        || (hasTerm && describes(match, term));
  }

  /** The contract only calls this term broad. Here any of its words may match any listed text. */
  private static boolean describes(Match match, String term) {
    var listed =
        (match.name() + " " + match.category() + match.roomTypes() + match.amenities())
            .toLowerCase(Locale.ROOT);
    return Stream.of(term.split("\\s+")).anyMatch(listed::contains);
  }

  private static List<Match> matchingProviders(Query query, FixtureMarkets market) {
    var matches = new java.util.ArrayList<Match>();
    String term = searchTerm(query);
    int requestedRooms = query.stay().rooms() == null ? 1 : query.stay().rooms();
    for (Provider provider : providers(market, query.stay().checkIn(), query.stay().checkOut())) {
      if (!query.categories().isEmpty() && !query.categories().contains(provider.category()))
        continue;
      if (!provider.name().toLowerCase(Locale.ROOT).contains(term)) continue;
      List<Room> rooms =
          provider.rooms().stream()
              .filter(
                  room ->
                      room.quantity() >= requestedRooms
                          && room.fits(query.stay(), requestedRooms)
                          && (query.roomTypes().isEmpty()
                              || query.roomTypes().contains(room.type()))
                          && room.amenities().containsAll(query.amenities()))
              .toList();
      int quantity = rooms.stream().mapToInt(Room::quantity).sum();
      if (rooms.isEmpty()) continue;
      var types = rooms.stream().map(Room::type).collect(Collectors.toUnmodifiableSet());
      var amenities =
          rooms.stream()
              .flatMap(room -> room.amenities().stream())
              .collect(Collectors.toUnmodifiableSet());
      int price = rooms.stream().map(Room::price).min(Comparator.naturalOrder()).orElseThrow();
      matches.add(
          new Match(
              provider.id(),
              provider.name(),
              provider.category(),
              market.city(),
              query.country(),
              market.code(),
              types,
              amenities,
              query.stay().checkIn() == null ? StockBasis.CATALOGUE : StockBasis.STAY_AVAILABILITY,
              quantity,
              BigDecimal.valueOf(price)));
    }
    return matches;
  }

  /** Matching and cursors share this, so equivalent spellings stay the same search. */
  private static String searchTerm(Query query) {
    return query.providerName() == null
        ? ""
        : query.providerName().strip().toLowerCase(Locale.ROOT);
  }

  private static String cursor(Mode mode, FixtureMarkets market, Query query, int offset) {
    var scope =
        List.of(
            mode,
            market.code(),
            searchTerm(query),
            query.categories().stream().sorted().toList(),
            query.roomTypes().stream().sorted().toList(),
            query.amenities().stream().sorted().toList(),
            query.stay(),
            query.limit(),
            offset);
    return UUID.nameUUIDFromBytes(scope.toString().getBytes(StandardCharsets.UTF_8)).toString();
  }

  static boolean withinFixtureWindow(LocalDate checkIn, LocalDate checkOut) {
    // Japan and South Korea share a calendar day.
    return withinFixtureWindow(checkIn, checkOut, LocalDate.now(ZoneId.of("Asia/Tokyo")));
  }

  static boolean withinFixtureWindow(LocalDate checkIn, LocalDate checkOut, LocalDate today) {
    // Keep the pinned January demo replayable.
    return checkIn == null
        || (!checkIn.isBefore(today) && !checkOut.isAfter(today.plusYears(1)))
        || (!checkIn.isBefore(LocalDate.of(2027, 1, 1))
            && !checkOut.isAfter(LocalDate.of(2027, 2, 1)));
  }

  record Provider(String id, String name, Category category, List<Room> rooms) {}

  record Room(RoomType type, Set<Amenity> amenities, int quantity, int price) {
    // Demo only. Each guest uses one place. A bunk sleeps one and the other rooms sleep two.
    boolean fits(
        io.roomscanner.customer.discovery.application.SearchProviders.Stay stay, int rooms) {
      int guests =
          (stay.adults() == null ? 0 : stay.adults())
              + (stay.children() == null ? 0 : stay.children());
      return guests <= rooms * (type == RoomType.BUNK_BED ? 1 : 2);
    }
  }
}
