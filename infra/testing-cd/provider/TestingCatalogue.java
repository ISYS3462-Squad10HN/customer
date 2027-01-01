package io.roomscanner.customer.discovery.fixtures;

import static io.roomscanner.customer.discovery.fixtures.FixtureDiscoveryApplication.providers;

import io.roomscanner.customer.discovery.application.SearchProviders.Catalogue;
import io.roomscanner.customer.discovery.application.SearchProviders.InvalidSelection;
import io.roomscanner.customer.discovery.application.SearchProviders.Match;
import io.roomscanner.customer.discovery.application.SearchProviders.Page;
import io.roomscanner.customer.discovery.application.SearchProviders.Query;
import io.roomscanner.customer.discovery.application.SearchProviders.StockBasis;
import io.roomscanner.customer.discovery.fixtures.FixtureDiscoveryApplication.Provider;
import io.roomscanner.customer.discovery.fixtures.FixtureDiscoveryApplication.Room;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeoutException;
import java.util.stream.Collectors;
import java.util.stream.Stream;

final class TestingCatalogue {
  /** Give every known preview city synthetic inventory on Testing. */
  static FixtureMarkets market(FixtureMarkets source) {
    if (source == null || source.basePrice() > 0) return source;
    int rate = 35 + Math.floorMod(source.code().hashCode(), 60);
    return new FixtureMarkets(source.code(), source.city(), rate);
  }

  private static class ProviderMarkets {
    static final java.util.Map<String, List<FixtureMarkets>> INDEX =
        FixtureMarkets.all().stream()
            .map(TestingCatalogue::market)
            .flatMap(
                m ->
                    providers(m, null, null).stream()
                        .map(p -> java.util.Map.entry(p.id().toLowerCase(Locale.ROOT), m)))
            .collect(
                Collectors.groupingBy(
                    java.util.Map.Entry::getKey,
                    Collectors.mapping(java.util.Map.Entry::getValue, Collectors.toList())));
  }

  static List<FixtureMarkets> marketsForProvider(String id) {
    return id == null
        ? List.of()
        : ProviderMarkets.INDEX.getOrDefault(id.toLowerCase(Locale.ROOT), List.of());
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

  private enum MatchMode {
    EXACT,
    LEGACY_OR
  }

  public static Page findExact(Query query) throws TimeoutException {
    return find(query, MatchMode.EXACT);
  }

  /** The contract's older search without a match mode: one matching criterion is enough. */
  static Page findAny(Query query) {
    return find(query, MatchMode.LEGACY_OR);
  }

  private static Page find(Query query, MatchMode mode) {
    var market = market(FixtureMarkets.resolve(query));
    var matching =
        withinFixtureWindow(query.stay().checkIn(), query.stay().checkOut())
            ? switch (mode) {
              case EXACT -> matchingProviders(query, market);
              case LEGACY_OR -> providersWithAnyCriterion(query, market);
            }
            : List.<Match>of();

    // Fixture-only cursors identify the preceding page boundary under the same criteria.
    int start = 0;
    if (query.cursor() != null) {
      for (int offset = query.limit(); offset < matching.size(); offset += query.limit()) {
        if (query.cursor().equals(cursor(query, market, mode, offset))) start = offset;
      }
      if (start == 0) throw new InvalidSelection(InvalidSelection.Reason.CURSOR);
    }
    int end = Math.min(start + query.limit(), matching.size());
    return new Page(
        matching.subList(start, end),
        end < matching.size() ? cursor(query, market, mode, end) : null);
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
    boolean hasTerm = query.providerName() != null && !query.providerName().isBlank();
    if (!hasTerm
        && query.categories().isEmpty()
        && query.roomTypes().isEmpty()
        && query.amenities().isEmpty()) return true;
    return query.categories().contains(match.category())
        || query.roomTypes().stream().anyMatch(match.roomTypes()::contains)
        || query.amenities().stream().anyMatch(match.amenities()::contains)
        || (hasTerm && describes(match, query.providerName()));
  }

  /** The contract only calls this term broad. Here any of its words may match any listed text. */
  private static boolean describes(Match match, String term) {
    var listed =
        (match.name() + " " + match.category() + match.roomTypes() + match.amenities())
            .toLowerCase(Locale.ROOT);
    return Stream.of(term.toLowerCase(Locale.ROOT).split("\\s+")).anyMatch(listed::contains);
  }

  private static String normalizedTerm(Query query) {
    return query.providerName() == null
        ? ""
        : query.providerName().strip().toLowerCase(Locale.ROOT);
  }

  private static List<Match> matchingProviders(Query query, FixtureMarkets market) {
    var matches = new java.util.ArrayList<Match>();
    String term = normalizedTerm(query);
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

  private static String cursor(Query query, FixtureMarkets market, MatchMode mode, int offset) {
    var scope =
        List.of(
            market.code(),
            mode,
            normalizedTerm(query),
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
}
