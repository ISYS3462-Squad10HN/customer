package io.roomscanner.customer.discovery.application;

import io.roomscanner.customer.discovery.application.PmsCatalogue.Branch;
import io.roomscanner.customer.discovery.application.PmsCatalogue.Market;
import io.roomscanner.customer.discovery.application.PmsCatalogue.Mode;
import io.roomscanner.customer.discovery.application.PmsCatalogue.Page;
import io.roomscanner.customer.discovery.application.PmsCatalogue.Provider;
import io.roomscanner.customer.discovery.application.PmsCatalogue.Room;
import io.roomscanner.customer.discovery.application.PmsCatalogue.Rooms;
import io.roomscanner.customer.discovery.application.PmsCatalogue.Search;
import io.roomscanner.customer.discovery.application.PmsCatalogue.Unavailable;
import java.util.HashSet;
import java.util.UUID;

/** Validate the complete reply before exposing any part of a page. PMS owns matching and order. */
public final class BrowsePartners {
  private final PmsCatalogue catalogue;

  public BrowsePartners(PmsCatalogue catalogue) {
    if (catalogue == null) throw new Unavailable();
    this.catalogue = catalogue;
  }

  public record Results(Market market, Page<Provider> page) {}

  public record Listings(Provider provider, Page<Room> page) {}

  private Market market(String code, String city, String country) {
    var market = catalogue.resolve(code, city, country);
    if (market == null
        || market.cityCode() == null
        || market.name() == null
        || market.name().isBlank()
        || !market.cityCode().matches("(VN|TH)-[A-Z]{3}")
        || !market.cityCode().startsWith(market.countryCode() + "-")
        || !"SQUAD-9".equals(market.squadCode())
        || (code != null && !code.equals(market.cityCode()))
        || (city != null && !city.equals(market.name()))
        || (country != null && !country.equals(market.countryCode()))) {
      throw new IllegalArgumentException("Unknown partner market");
    }
    return market;
  }

  public Results search(SearchProviders.Query query, Mode mode) {
    Market market = market(query.cityCode(), query.city(), query.country());
    var page =
        catalogue.search(
            new Search(
                market.cityCode(),
                query.providerName(),
                mode,
                query.categories(),
                query.roomTypes(),
                query.amenities(),
                query.limit(),
                query.cursor()));
    checkPage(page, query.limit(), query.cursor());
    var ids = new HashSet<UUID>();
    for (Provider provider : page.items()) {
      if (provider.providerId() == null
          || !ids.add(provider.providerId())
          || !market.squadCode().equals(provider.squadCode())
          || provider.branches() == null
          || provider.branches().isEmpty()
          || provider.lowestPricePerNight() == null
          || provider.availableQuantity() < 0
          || provider.lowestPricePerNight().signum() < 0) {
        throw new Unavailable();
      }
      var branches = new HashSet<UUID>();
      for (Branch branch : provider.branches()) {
        checkBranch(branch, market);
        if (!branches.add(branch.branchId())) throw new Unavailable();
      }
    }
    return new Results(market, page);
  }

  public Listings list(Rooms request) {
    var market = market(request.cityCode(), null, null);
    // API-03 supplies the provider header only. Its full branch list cannot replace API-02 matches.
    var provider = catalogue.provider(request.providerId(), market.cityCode());
    if (!request.providerId().equals(provider.providerId())
        || !market.squadCode().equals(provider.squadCode())) throw new Unavailable();
    var page = catalogue.rooms(request);
    checkPage(page, request.limit(), request.cursor());
    for (Room room : page.items()) {
      checkRoom(room, market);
      if (room.providerId() != null && !request.providerId().equals(room.providerId()))
        throw new Unavailable();
      if (request.branchId() != null && !request.branchId().equals(room.branch().branchId())) {
        throw new Unavailable();
      }
    }
    return new Listings(provider, page);
  }

  public Room detail(UUID providerId, String cityCode, UUID roomId) {
    var market = market(cityCode, null, null);
    var room = catalogue.detail(providerId, market.cityCode(), roomId);
    checkRoom(room, market);
    if (!providerId.equals(room.providerId()) || !roomId.equals(room.roomId()))
      throw new Unavailable();
    return room;
  }

  private static void checkPage(Page<?> page, int limit, String cursor) {
    if (page.items().size() > limit || (cursor != null && cursor.equals(page.nextCursor()))) {
      throw new Unavailable();
    }
  }

  private static void checkRoom(Room room, Market market) {
    checkBranch(room.branch(), market);
    if (!market.squadCode().equals(room.squadCode())
        || room.roomId() == null
        || room.availableQuantity() < 0
        || room.pricePerNight() == null
        || room.pricePerNight().signum() < 0) throw new Unavailable();
  }

  private static void checkBranch(Branch branch, Market market) {
    if (branch == null
        || branch.branchId() == null
        || branch.name() == null
        || branch.name().isBlank()
        || branch.address() == null
        || branch.address().isBlank()
        || !market.cityCode().equals(branch.cityCode())
        || !market.countryCode().equals(branch.countryCode())) throw new Unavailable();
  }
}
