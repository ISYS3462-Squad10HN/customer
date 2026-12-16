package io.roomscanner.customer.discovery.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.roomscanner.customer.discovery.application.PmsCatalogue.Branch;
import io.roomscanner.customer.discovery.application.PmsCatalogue.Market;
import io.roomscanner.customer.discovery.application.PmsCatalogue.Mode;
import io.roomscanner.customer.discovery.application.PmsCatalogue.Page;
import io.roomscanner.customer.discovery.application.PmsCatalogue.Room;
import io.roomscanner.customer.discovery.application.PmsCatalogue.Rooms;
import io.roomscanner.customer.discovery.application.PmsCatalogue.Unavailable;
import io.roomscanner.customer.discovery.fixtures.FixturePartners;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class BrowsePartnersTest {
  private final FixturePartners sample = new FixturePartners();
  private final PmsCatalogue source = mock(PmsCatalogue.class);
  private final BrowsePartners browse = new BrowsePartners(source);
  private final Market city = sample.resolve("VN-DAD", null, null);
  private final UUID id = new UUID(5, 1);

  @Test
  void rejectsWrongBranchOwnerCityAndDetailRatherThanSilentlyDroppingRooms() {
    var provider = sample.provider(id, city.cityCode());
    when(source.resolve(any(), any(), any())).thenReturn(city);
    when(source.provider(id, city.cityCode())).thenReturn(provider);
    var request = new Rooms(id, city.cityCode(), provider.branches().getLast().branchId(), 1, null);
    var wrong = sample.rooms(new Rooms(id, city.cityCode(), null, 1, null));
    when(source.rooms(request)).thenReturn(wrong);
    assertThatThrownBy(() -> browse.list(request)).isInstanceOf(Unavailable.class);
    var room = wrong.items().getFirst();
    var branch = room.branch();
    var other = new Branch(branch.branchId(), branch.name(), branch.address(), "VN-HAN", "VN");
    when(source.detail(any(), any(), any()))
        .thenReturn(changed(room, "SQUAD-10", branch), changed(room, "SQUAD-9", other), room);
    for (int i = 0; i < 3; i++) {
      assertThatThrownBy(() -> browse.detail(id, city.cityCode(), id))
          .isInstanceOf(Unavailable.class);
    }
    assertThatThrownBy(() -> new BrowsePartners(null)).isInstanceOf(Unavailable.class);
  }

  private Room changed(Room room, String owner, Branch branch) {
    return new Room(
        room.roomId(),
        owner,
        branch,
        room.name(),
        room.roomType(),
        room.amenities(),
        room.availableQuantity(),
        room.pricePerNight(),
        room.imageUrls(),
        id);
  }

  @Test
  void pmsReadsPastWithdrawalsAndOwnsExpiry() {
    when(source.resolve(any(), any(), any())).thenReturn(city);
    var query =
        new SearchProviders.Query(
            city.name(),
            "VN",
            city.cityCode(),
            "Sơn Trà",
            java.util.Set.of(),
            java.util.Set.of(),
            java.util.Set.of(),
            1,
            null,
            "opaque");
    var later = sample.provider(id, city.cityCode());
    when(source.search(any()))
        .thenReturn(new Page<>(List.of(later), null))
        .thenThrow(new PmsCatalogue.InvalidCursor());
    assertThat(browse.search(query, Mode.ANY).page().items()).containsExactly(later);
    assertThatThrownBy(() -> browse.search(query, Mode.ANY))
        .isInstanceOf(PmsCatalogue.InvalidCursor.class);
    assertThatThrownBy(() -> new Page<>(List.of(), "still-more")).isInstanceOf(Unavailable.class);
    assertThat(new Page<>(List.of(), null).items()).isEmpty();
  }
}
