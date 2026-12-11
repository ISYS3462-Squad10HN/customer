package io.roomscanner.customer.discovery.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.roomscanner.customer.discovery.adapters.in.web.SearchQueryMapper;
import io.roomscanner.customer.discovery.application.SearchProviders.Amenity;
import io.roomscanner.customer.discovery.application.SearchProviders.Category;
import io.roomscanner.customer.discovery.application.SearchProviders.Match;
import io.roomscanner.customer.discovery.application.SearchProviders.Page;
import io.roomscanner.customer.discovery.application.SearchProviders.Query;
import io.roomscanner.customer.discovery.application.SearchProviders.RoomType;
import io.roomscanner.customer.discovery.application.SearchProviders.SourceUnavailable;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.Test;

class SearchProvidersTest {
  @Test
  void mapsTypedFiltersAndReturnsExactMatchBeforePageLimit() {
    Query query = query("  TOKyo  ");
    assertThat(query.providerName()).isEqualTo("TOKyo");
    assertThat(query.categories()).containsExactly(Category.HOTEL);
    assertThat(query.roomTypes()).containsExactly(RoomType.DOUBLE_BED);
    assertThat(query.amenities()).containsExactlyInAnyOrder(Amenity.FREE_WIFI, Amenity.KITCHEN);
    assertThat(new SearchProviders(SearchProvidersTest::fixture).search(query).matches())
        .extracting(Match::id)
        .containsExactly("eligible");
  }

  @Test
  void distinguishesEmptyPageFromTimeout() {
    assertThat(new SearchProviders(SearchProvidersTest::fixture).search(query("Osaka")).matches())
        .isEmpty();
    SearchProviders timedOut =
        new SearchProviders(
            q -> {
              throw new TimeoutException("fixture");
            });
    assertThatThrownBy(() -> timedOut.search(query(null)))
        .isInstanceOf(SourceUnavailable.class)
        .hasCauseInstanceOf(TimeoutException.class);
  }

  @Test
  void acceptsAbsentFiltersAndDefaultLimit() {
    Query query = SearchQueryMapper.map(" Tokyo ", "JP", null, " ", null, null, null, null);
    assertThat(query.city()).isEqualTo("Tokyo");
    assertThat(query.cityCode()).isNull();
    assertThat(query.providerName()).isNull();
    assertThat(query.categories()).isEmpty();
    assertThat(query.limit()).isEqualTo(10);
    assertThat(new SearchProviders(SearchProvidersTest::fixture).search(query).matches())
        .extracting(Match::id)
        .containsExactly("split", "eligible");
  }

  @Test
  void rejectsMalformedFiltersBeforeCallingCatalogue() {
    assertInvalid("", "JP", "JP-TYO", null, null, null);
    assertInvalid("x".repeat(101), "JP", null, null, null, null);
    assertInvalid("Tokyo", "jp", null, null, null, null);
    assertInvalid("Tokyo", "JP", "KR-SEL", null, null, null);
    assertInvalid("Tokyo", "JP", "JP-TOOLONG", null, null, null);
    assertInvalid("Tokyo", "JP", null, "x".repeat(101), null, null);
    assertInvalid("Tokyo", "JP", null, null, List.of("HELICOPTER"), null);
    assertInvalid("Tokyo", "JP", null, null, Arrays.asList((String) null), null);
    assertInvalid("Tokyo", "JP", null, null, null, 0);
    assertInvalid("Tokyo", "JP", null, null, null, 51);
  }

  private static void assertInvalid(
      String city, String country, String code, String q, List<String> amenities, Integer limit) {
    assertThatThrownBy(
            () -> SearchQueryMapper.map(city, country, code, q, null, null, amenities, limit))
        .isInstanceOf(IllegalArgumentException.class);
  }

  private static Query query(String q) {
    return SearchQueryMapper.map(
        "Tokyo",
        "JP",
        "JP-TYO",
        q,
        List.of("HOTEL"),
        List.of("DOUBLE_BED"),
        List.of("FREE_WIFI", "KITCHEN"),
        1);
  }

  // Synthetic catalogue: deliberately place the cross-room false positive first.
  // This verifies expected acceptance behavior, not a production PP implementation.
  private static Page fixture(Query query) {
    List<List<Room>> rooms =
        List.of(
            List.of(
                new Room(RoomType.DOUBLE_BED, Set.of(Amenity.FREE_WIFI)),
                new Room(RoomType.SINGLE_TWIN_BED, Set.of(Amenity.KITCHEN))),
            List.of(new Room(RoomType.DOUBLE_BED, Set.of(Amenity.FREE_WIFI, Amenity.KITCHEN))));
    List<Match> providers =
        List.of(new Match("split", "Tokyo A"), new Match("eligible", "Tokyo B"));
    var matches =
        java.util.stream.IntStream.range(0, providers.size())
            .filter(
                i ->
                    query.providerName() == null
                        || providers
                            .get(i)
                            .name()
                            .toLowerCase(Locale.ROOT)
                            .contains(query.providerName().toLowerCase(Locale.ROOT)))
            .filter(
                i ->
                    rooms.get(i).stream()
                        .anyMatch(
                            room ->
                                (query.roomTypes().isEmpty()
                                        || query.roomTypes().contains(room.type()))
                                    && room.amenities().containsAll(query.amenities())))
            .limit(query.limit())
            .mapToObj(providers::get)
            .toList();
    return new Page(matches, null);
  }

  private record Room(RoomType type, Set<Amenity> amenities) {}
}
