package io.roomscanner.customer.discovery.fixtures;

import io.roomscanner.customer.discovery.DiscoveryServiceApplication;
import io.roomscanner.customer.discovery.application.SearchProviders.Amenity;
import io.roomscanner.customer.discovery.application.SearchProviders.Catalogue;
import io.roomscanner.customer.discovery.application.SearchProviders.Category;
import io.roomscanner.customer.discovery.application.SearchProviders.Match;
import io.roomscanner.customer.discovery.application.SearchProviders.Page;
import io.roomscanner.customer.discovery.application.SearchProviders.Query;
import io.roomscanner.customer.discovery.application.SearchProviders.RoomType;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeoutException;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.web.servlet.function.RouterFunction;
import org.springframework.web.servlet.function.RouterFunctions;
import org.springframework.web.servlet.function.ServerResponse;

/** Synthetic catalogue on the test classpath. Run it explicitly with spring-boot:test-run. */
@TestConfiguration(proxyBeanMethods = false)
public class FixtureDiscoveryApplication {
  public static final String NO_DATABASE =
      "spring.autoconfigure.exclude=org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration";

  public static final String ELIGIBLE_ID = "01a1f640-bc00-7cf6-bcad-121d5cd73070";
  public static final String SPLIT_ID = "01a1f640-bc00-7cf6-bcad-121d5cd73071";

  private static final List<Provider> TOKYO =
      Stream.concat(
              Stream.of(
                  new Provider(
                      SPLIT_ID,
                      "Tokyo A Hotel",
                      List.of(
                          new Room(RoomType.DOUBLE_BED, Set.of(Amenity.FREE_WIFI), 2, 45),
                          new Room(RoomType.SINGLE_TWIN_BED, Set.of(Amenity.KITCHEN), 3, 25))),
                  new Provider(
                      ELIGIBLE_ID,
                      "Tokyo B Hotel",
                      List.of(
                          new Room(
                              RoomType.DOUBLE_BED,
                              Set.of(Amenity.FREE_WIFI, Amenity.KITCHEN),
                              4,
                              58),
                          new Room(RoomType.SINGLE_TWIN_BED, Set.of(Amenity.FREE_WIFI), 7, 15)))),
              IntStream.rangeClosed(1, 10)
                  .mapToObj(
                      number ->
                          new Provider(
                              new UUID(0, number).toString(),
                              String.format(Locale.ROOT, "Tokyo Demo Lodge %02d", number),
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

  @Bean
  Catalogue fixtureCatalogue() {
    return FixtureDiscoveryApplication::findExact;
  }

  @Bean
  RouterFunction<ServerResponse> fixtureProviderRooms() {
    return RouterFunctions.route()
        .GET("/providers/{providerId}/rooms", FixtureRoomList::list)
        .GET("/providers/{providerId}/rooms/{roomId}", FixtureRoomList::detail)
        .build();
  }

  public static Page findExact(Query query) throws TimeoutException {
    var market = FixtureMarkets.resolve(query);
    if (market.code().equals("KR-SEL")) {
      throw new TimeoutException("Synthetic Seoul catalogue outage");
    }
    var matching =
        withinFixtureWindow(query.stay().checkIn(), query.stay().checkOut())
                && (query.categories().isEmpty() || query.categories().contains(Category.HOTEL))
            ? matchingProviders(query, market)
            : List.<Match>of();

    // Fixture-only cursors identify the preceding page boundary under the same criteria.
    int start = 0;
    if (query.cursor() != null) {
      for (int offset = query.limit(); offset < matching.size(); offset += query.limit()) {
        if (query.cursor().equals(cursor(query, offset))) start = offset;
      }
      if (start == 0) throw new IllegalArgumentException("Invalid fixture cursor");
    }
    int end = Math.min(start + query.limit(), matching.size());
    return new Page(
        matching.subList(start, end), end < matching.size() ? cursor(query, end) : null);
  }

  static List<Provider> providers(FixtureMarkets market) {
    return switch (market.code()) {
      case "JP-TYO" -> TOKYO;
      case "JP-KYO",
          "JP-OSA",
          "JP-SPK",
          "JP-FUK",
          "JP-NRA",
          "KR-PUS",
          "KR-ICN",
          "KR-TAE",
          "KR-CJU" ->
          List.of(
              new Provider(
                  UUID.nameUUIDFromBytes(market.code().getBytes(StandardCharsets.UTF_8)).toString(),
                  market.city() + " Garden Hotel",
                  List.of(
                      new Room(
                          RoomType.DOUBLE_BED, Set.of(Amenity.FREE_WIFI, Amenity.KITCHEN), 3, 64),
                      new Room(RoomType.SINGLE_TWIN_BED, Set.of(Amenity.FREE_WIFI), 2, 48))));
      default -> List.of();
    };
  }

  private static List<Match> matchingProviders(Query query, FixtureMarkets market) {
    var matches = new java.util.ArrayList<Match>();
    String term = query.providerName() == null ? "" : query.providerName().toLowerCase(Locale.ROOT);
    int requestedRooms = query.stay().rooms() == null ? 1 : query.stay().rooms();
    for (Provider provider : providers(market)) {
      if (!provider.name().toLowerCase(Locale.ROOT).contains(term)) continue;
      List<Room> rooms =
          provider.rooms().stream()
              .filter(
                  room ->
                      (query.roomTypes().isEmpty() || query.roomTypes().contains(room.type()))
                          && room.amenities().containsAll(query.amenities()))
              .toList();
      int quantity = rooms.stream().mapToInt(Room::quantity).sum();
      if (quantity < requestedRooms) continue;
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
              Category.HOTEL,
              market.city(),
              query.country(),
              market.code(),
              types,
              amenities,
              quantity,
              BigDecimal.valueOf(price)));
    }
    return matches;
  }

  private static String cursor(Query query, int offset) {
    var scope =
        List.of(
            query.city(),
            query.country(),
            String.valueOf(query.cityCode()),
            String.valueOf(query.providerName()),
            query.categories().stream().sorted().toList(),
            query.roomTypes().stream().sorted().toList(),
            query.amenities().stream().sorted().toList(),
            query.stay(),
            query.limit(),
            offset);
    return UUID.nameUUIDFromBytes(scope.toString().getBytes(StandardCharsets.UTF_8)).toString();
  }

  static boolean withinFixtureWindow(LocalDate checkIn, LocalDate checkOut) {
    return checkIn == null
        || (!checkIn.isBefore(LocalDate.of(2027, 1, 1))
            && !checkOut.isAfter(LocalDate.of(2027, 2, 1)));
  }

  record Provider(String id, String name, List<Room> rooms) {}

  record Room(RoomType type, Set<Amenity> amenities, int quantity, int price) {}
}
