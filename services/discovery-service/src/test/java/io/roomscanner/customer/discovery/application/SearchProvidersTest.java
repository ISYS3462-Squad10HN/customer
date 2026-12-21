package io.roomscanner.customer.discovery.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.roomscanner.customer.discovery.adapters.in.web.SearchQueryMapper;
import io.roomscanner.customer.discovery.application.SearchProviders.Amenity;
import io.roomscanner.customer.discovery.application.SearchProviders.Category;
import io.roomscanner.customer.discovery.application.SearchProviders.Match;
import io.roomscanner.customer.discovery.application.SearchProviders.Query;
import io.roomscanner.customer.discovery.application.SearchProviders.RoomType;
import io.roomscanner.customer.discovery.application.SearchProviders.SourceUnavailable;
import io.roomscanner.customer.discovery.fixtures.FixtureDiscoveryApplication;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.Test;

class SearchProvidersTest {
  @Test
  void fullTextPreservesProviderPagesAndRejectsOldReaders() {
    var request =
        SearchQueryMapper.map(
            "Tokyo",
            "JP",
            "JP-TYO",
            "Single Bed Free WiFi Homestay",
            null,
            List.of("SINGLE_TWIN_BED"),
            List.of("FREE_WIFI"),
            1);
    var first =
        new SearchProviders.Page(
            List.of(
                new Match(
                    FixtureDiscoveryApplication.ELIGIBLE_ID,
                    "A",
                    Category.HOMESTAY,
                    "Tokyo",
                    "JP",
                    "JP-TYO",
                    java.util.Set.of(RoomType.SINGLE_TWIN_BED),
                    java.util.Set.of(Amenity.FREE_WIFI),
                    SearchProviders.StockBasis.CATALOGUE,
                    1,
                    java.math.BigDecimal.TEN)),
            "opaque");
    assertThat(
            SearchProviders.searchFullText(
                request,
                q -> {
                  assertThat(q).isEqualTo(request);
                  return new SearchProviders.RankedReply("FULL_TEXT_V1", first);
                }))
        .isEqualTo(first);
    var empty = new SearchProviders.Page(List.of(), null);
    assertThat(
            SearchProviders.searchFullText(
                request, q -> new SearchProviders.RankedReply("FULL_TEXT_V1", empty)))
        .isEqualTo(empty);
    assertThatThrownBy(
            () ->
                SearchProviders.searchFullText(
                    request, q -> new SearchProviders.RankedReply("EXACT", first)))
        .isInstanceOf(SourceUnavailable.class);
    assertThatThrownBy(
            () ->
                SearchProviders.searchFullText(
                    request,
                    q -> {
                      throw new TimeoutException();
                    }))
        .isInstanceOf(SourceUnavailable.class);
  }

  @Test
  void mapsTypedFiltersAndReturnsExactMatchBeforePageLimit() {
    Query query = query("  TOKyo  ");
    assertThat(query.providerName()).isEqualTo("TOKyo");
    assertThat(query.categories()).containsExactly(Category.HOTEL);
    assertThat(query.roomTypes()).containsExactly(RoomType.DOUBLE_BED);
    assertThat(query.amenities()).containsExactlyInAnyOrder(Amenity.FREE_WIFI, Amenity.KITCHEN);
    assertThat(new SearchProviders(FixtureDiscoveryApplication::findExact).search(query).matches())
        .extracting(Match::id)
        .containsExactly(FixtureDiscoveryApplication.ELIGIBLE_ID);
  }

  @Test
  void distinguishesEmptyPageFromTimeout() {
    assertThat(
            new SearchProviders(FixtureDiscoveryApplication::findExact)
                .search(query("Osaka"))
                .matches())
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
    var page = new SearchProviders(FixtureDiscoveryApplication::findExact).search(query);
    assertThat(page.matches())
        .extracting(Match::id)
        .hasSize(10)
        .startsWith(FixtureDiscoveryApplication.SPLIT_ID, FixtureDiscoveryApplication.ELIGIBLE_ID);
    assertThat(page.nextCursor()).isNotBlank();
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
}
