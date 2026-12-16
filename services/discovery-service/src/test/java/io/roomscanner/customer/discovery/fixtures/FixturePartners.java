package io.roomscanner.customer.discovery.fixtures;

import io.roomscanner.customer.discovery.application.PmsCatalogue;
import io.roomscanner.customer.discovery.application.SearchProviders.Amenity;
import io.roomscanner.customer.discovery.application.SearchProviders.Category;
import io.roomscanner.customer.discovery.application.SearchProviders.RoomType;
import java.math.BigDecimal;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/** Two synthetic properties of the same provider. No production partner registration. */
public final class FixturePartners implements PmsCatalogue {
  private static final UUID HOTEL = new UUID(5, 1);
  private static final Market CITY = new Market("VN-DAD", "Da Nang", "VN", "SQUAD-9");
  private static final Branch RIVER =
      new Branch(new UUID(6, 1), "Riverside", "12 Bạch Đằng, Hải Châu, Đà Nẵng", "VN-DAD", "VN");
  private static final Branch BEACH =
      new Branch(
          new UUID(6, 2), "Beach House", "24 Võ Nguyên Giáp, Sơn Trà, Đà Nẵng", "VN-DAD", "VN");
  private static final List<Branch> BOTH = List.of(RIVER, BEACH);
  private static final Set<ListingAmenity> FEATURES =
      Set.of(
          ListingAmenity.FREE_WIFI,
          ListingAmenity.AIR_CONDITIONING,
          ListingAmenity.PRIVATE_BATHROOM,
          ListingAmenity.DISABLED_FACILITIES);
  private static final BigDecimal PRICE = new BigDecimal("45.00");

  @Override
  public Market resolve(String code, String name, String country) {
    return CITY;
  }

  private static Provider summary(List<Branch> branches) {
    return new Provider(
        HOTEL,
        CITY.squadCode(),
        "Lantern Hotel",
        Category.HOTEL,
        branches,
        Set.of(RoomType.DOUBLE_BED),
        FEATURES,
        branches.size() * 2,
        PRICE);
  }

  @Override
  public Page<Provider> search(Search request) {
    if (request.cursor() != null) throw new InvalidCursor();
    var branches = BOTH;
    String q = request.q() == null ? "" : request.q().toLowerCase(Locale.ROOT);
    boolean byName = "lantern hotel".contains(q);
    boolean category = request.providerCategories().contains(Category.HOTEL);
    boolean type = request.roomTypes().contains(RoomType.DOUBLE_BED);
    if (request.matchMode() == Mode.ALL) {
      if (!byName
          || (!request.providerCategories().isEmpty() && !category)
          || (!request.roomTypes().isEmpty() && !type)
          || !Set.of(Amenity.FREE_WIFI).containsAll(request.amenities())) {
        branches = List.of();
      }
    } else if (!category && !type && !request.amenities().contains(Amenity.FREE_WIFI)) {
      boolean unfiltered =
          request.providerCategories().isEmpty()
              && request.roomTypes().isEmpty()
              && request.amenities().isEmpty()
              && q.isEmpty();
      branches =
          BOTH.stream()
              .filter(
                  b -> {
                    String text =
                        ("Lantern Hotel Double Bed Free WiFi Air Conditioning Private Bathroom Disabled Facilities " + b.name() + " " + b.address())
                            .toLowerCase(Locale.ROOT);
                    return unfiltered
                        || java.util.Arrays.stream(q.split("\\s+"))
                            .anyMatch(term -> !term.isBlank() && text.contains(term));
                  })
              .toList();
    }
    return new Page<>(branches.isEmpty() ? List.of() : List.of(summary(branches)), null);
  }

  @Override
  public Provider provider(UUID id, String cityCode) {
    if (!HOTEL.equals(id)) throw new Missing();
    return summary(BOTH);
  }

  private static Room room(Branch branch, int index) {
    return new Room(
        new UUID(branch.branchId().getLeastSignificantBits(), index),
        CITY.squadCode(),
        branch,
        "Double " + index,
        RoomType.DOUBLE_BED,
        FEATURES,
        1,
        PRICE,
        List.of(),
        HOTEL);
  }

  @Override
  public Page<Room> rooms(Rooms request) {
    var rooms =
        BOTH.stream()
            .filter(b -> request.branchId() == null || request.branchId().equals(b.branchId()))
            .flatMap(b -> List.of(room(b, 1), room(b, 2)).stream())
            .toList();
    String scope = request.branchId() + "-" + request.limit() + "-";
    int start = 0;
    if (request.cursor() != null) {
      for (int i = 1; i < rooms.size(); i++) {
        if (request.cursor().equals(scope + i)) start = i;
      }
      if (start == 0) throw new InvalidCursor();
    }
    // Short pages make Load more exercisable even with only two sample rooms.
    int end = Math.min(rooms.size(), start + 1);
    return new Page<>(rooms.subList(start, end), end < rooms.size() ? scope + end : null);
  }

  @Override
  public Room detail(UUID id, String cityCode, UUID roomId) {
    provider(id, cityCode);
    return BOTH.stream()
        .flatMap(b -> List.of(room(b, 1), room(b, 2)).stream())
        .filter(room -> room.roomId().equals(roomId))
        .findFirst()
        .orElseThrow(Missing::new);
  }
}
