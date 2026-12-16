package io.roomscanner.customer.discovery.application;

import io.roomscanner.customer.discovery.application.SearchProviders.Amenity;
import io.roomscanner.customer.discovery.application.SearchProviders.Category;
import io.roomscanner.customer.discovery.application.SearchProviders.RoomType;
import java.math.BigDecimal;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Discovery's partner port. A transport must validate the correlated SQUAD-10 reply, decode USD
 * Money.value exactly, and translate PMS errors. No live binding until Part 1 is deployed. These
 * are application projections, not Kafka envelopes.
 */
public interface PmsCatalogue {
  // Resolve exactly one entry in the trusted PMS-API-01 catalogue. Never route by a client owner.
  Market resolve(String cityCode, String city, String country);

  Page<Provider> search(Search request);

  Provider provider(UUID providerId, String cityCode);

  Page<Room> rooms(Rooms request);

  Room detail(UUID providerId, String cityCode, UUID roomId);

  record Market(String cityCode, String name, String countryCode, String squadCode) {}

  enum Mode {
    ALL,
    ANY
  }

  record Search(
      String cityCode,
      String q,
      Mode matchMode,
      Set<Category> providerCategories,
      Set<RoomType> roomTypes,
      Set<Amenity> amenities,
      int limit,
      String cursor) {}

  record Rooms(UUID providerId, String cityCode, UUID branchId, int limit, String cursor) {}

  record Page<T>(List<T> items, String nextCursor) {
    public Page {
      items = List.copyOf(items);
      if (nextCursor != null
          && (items.isEmpty() || nextCursor.isBlank() || nextCursor.length() > 1024)) {
        throw new Unavailable();
      }
    }
  }

  record Branch(UUID branchId, String name, String address, String cityCode, String countryCode) {}

  /** Shared listings can include amenities outside the local PP search vocabulary. */
  enum ListingAmenity {
    FREE_WIFI,
    KITCHEN,
    WASHING_MACHINE,
    PETS_ALLOWED,
    AIR_CONDITIONING,
    PRIVATE_BATHROOM,
    DISABLED_FACILITIES
  }

  record Provider(
      UUID providerId,
      String squadCode,
      String name,
      Category category,
      List<Branch> branches,
      Set<RoomType> roomTypes,
      Set<ListingAmenity> amenities,
      int availableQuantity,
      BigDecimal lowestPricePerNight) {}

  record Room(
      UUID roomId,
      String squadCode,
      Branch branch,
      String name,
      RoomType roomType,
      Set<ListingAmenity> amenities,
      int availableQuantity,
      BigDecimal pricePerNight,
      List<String> imageUrls,
      UUID providerId) {}

  final class InvalidCursor extends RuntimeException {}

  final class Missing extends RuntimeException {}

  final class Unavailable extends RuntimeException {}
}
