package io.roomscanner.customer.discovery.fixtures;

import static org.assertj.core.api.Assertions.assertThat;

import io.roomscanner.customer.discovery.adapters.in.web.SearchQueryMapper;
import io.roomscanner.customer.discovery.application.SearchProviders.Amenity;
import io.roomscanner.customer.discovery.application.SearchProviders.Category;
import io.roomscanner.customer.discovery.application.SearchProviders.RoomType;
import java.util.EnumSet;
import java.util.HashSet;
import org.junit.jupiter.api.Test;

class FixtureInventoryTest {
  @Test
  void everySeededMarketHasDistinctLinksAndConsistentPricesAndCounts() throws Exception {
    var providers = new HashSet<String>();
    var rooms = new HashSet<String>();
    var branches = new HashSet<java.util.UUID>();
    int cities = 0;
    for (var market : FixtureMarkets.all()) {
      if (market.basePrice() == 0) continue;
      cities++;
      var query =
          SearchQueryMapper.map(
              market.city(),
              market.code().substring(0, 2),
              market.code(),
              null,
              null,
              null,
              null,
              50);
      var page = FixtureDiscoveryApplication.findExact(query);
      assertThat(page.nextCursor()).isNull();
      var inventory = FixtureDiscoveryApplication.providers(market, null, null);
      assertThat(page.matches()).hasSameSizeAs(inventory);
      var categories = EnumSet.noneOf(Category.class);
      var types = EnumSet.noneOf(RoomType.class);
      var amenities = EnumSet.noneOf(Amenity.class);
      for (var provider : inventory) {
        providers.add(provider.id());
        categories.add(provider.category());
        var result =
            page.matches().stream()
                .filter(match -> match.id().equals(provider.id()))
                .findFirst()
                .orElseThrow();
        var listings =
            provider.rooms().stream()
                .map(
                    room ->
                        FixtureRoomList.project(market.code(), provider.id(), room, false, true))
                .toList();
        assertThat(result.availableRooms())
            .isEqualTo(listings.stream().mapToInt(room -> room.listedQuantity()).sum());
        assertThat(result.fromPrice())
            .isEqualByComparingTo(
                listings.stream()
                    .map(room -> room.pricePerNight())
                    .min(java.math.BigDecimal::compareTo)
                    .orElseThrow());
        for (var room : listings) {
          assertThat(rooms.add(room.roomId())).as(room.roomId()).isTrue();
          branches.add(room.branchId());
          if (room.branchAddress() != null)
            assertThat(room.branchAddress()).contains(market.city());
          types.add(room.roomType());
          amenities.addAll(room.amenities());
        }
      }
      assertThat(categories).containsExactlyInAnyOrder(Category.values());
      assertThat(types).containsExactlyInAnyOrder(RoomType.values());
      assertThat(amenities).containsExactlyInAnyOrder(Amenity.values());
    }
    assertThat(cities).isEqualTo(29);
    assertThat(providers).hasSize(356);
    assertThat(rooms).hasSize(619);
    assertThat(branches).hasSize(445);
  }
}
