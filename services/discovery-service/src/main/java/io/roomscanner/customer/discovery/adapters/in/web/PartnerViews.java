package io.roomscanner.customer.discovery.adapters.in.web;

import io.roomscanner.customer.discovery.application.BrowsePartners.Listings;
import io.roomscanner.customer.discovery.application.PmsCatalogue;
import io.roomscanner.customer.discovery.application.PmsCatalogue.Market;
import io.roomscanner.customer.discovery.application.PmsCatalogue.Provider;
import io.roomscanner.customer.discovery.application.SearchProviders.Amenity;
import io.roomscanner.customer.discovery.application.SearchProviders.Category;
import io.roomscanner.customer.discovery.application.SearchProviders.RoomType;
import java.math.BigDecimal;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** Keep catalogue quantities separate from quantities checked against a stay. */
final class PartnerViews {
  private PartnerViews() {}

  record Branch(UUID branchId, String name, String address) {}

  record Summary(
      UUID providerId,
      String providerName,
      Category category,
      String city,
      String country,
      String cityCode,
      String sourceSquadId,
      List<Branch> branches,
      Set<RoomType> offeredRoomTypes,
      Set<Amenity> amenities,
      String stockBasis,
      int listedRoomCount,
      BigDecimal startingPricePerNight) {}

  static Summary summary(Provider provider, Market market) {
    var branches =
        provider.branches().stream()
            .map(b -> new Branch(b.branchId(), b.name(), b.address()))
            .toList();
    return new Summary(
        provider.providerId(),
        provider.name(),
        provider.category(),
        market.name(),
        market.countryCode(),
        market.cityCode(),
        provider.squadCode(),
        branches,
        provider.roomTypes(),
        provider.amenities(),
        "CATALOGUE",
        provider.availableQuantity(),
        provider.lowestPricePerNight());
  }

  record Room(
      UUID roomId,
      String roomName,
      RoomType roomType,
      String cityCode,
      String sourceSquadId,
      UUID branchId,
      String branchName,
      String branchAddress,
      Set<Amenity> amenities,
      List<String> images,
      String stockBasis,
      int listedQuantity,
      BigDecimal pricePerNight,
      Void discountPolicy) {}

  static Room room(PmsCatalogue.Room item) {
    var branch = item.branch();
    return new Room(
        item.roomId(),
        item.name(),
        item.roomType(),
        branch.cityCode(),
        item.squadCode(),
        branch.branchId(),
        branch.name(),
        branch.address(),
        item.amenities(),
        item.imageUrls(),
        "CATALOGUE",
        item.availableQuantity(),
        item.pricePerNight(),
        null);
  }

  record RoomList(
      UUID providerId,
      String providerName,
      Category category,
      List<Room> rooms,
      String nextCursor) {}

  static RoomList list(Listings result) {
    var provider = result.provider();
    return new RoomList(
        provider.providerId(),
        provider.name(),
        provider.category(),
        result.page().items().stream().map(PartnerViews::room).toList(),
        result.page().nextCursor());
  }
}
