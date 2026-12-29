package io.roomscanner.customer.event.application;

import io.roomscanner.customer.event.application.EventAdministration.EventStore;
import io.roomscanner.customer.event.application.EventAdministration.MarketDirectory;
import io.roomscanner.customer.event.application.EventFavouriteService.Failure;
import io.roomscanner.customer.event.application.EventFavouriteService.Rejected;
import io.roomscanner.customer.event.domain.RegionalEvent;
import java.util.List;
import java.util.UUID;
import java.util.function.BooleanSupplier;

public final class EventCatalogue {
  public record Entry(RegionalEvent event, boolean favourite) {}

  public interface Store extends EventStore {
    List<Entry> page(UUID customer, String country, String code, UUID after, int limit);
  }

  private final Store store;
  private final MarketDirectory markets;
  private final EventFavouriteService favourites;

  public EventCatalogue(Store store, MarketDirectory markets, EventFavouriteService favourites) {
    this.store = store;
    this.markets = markets;
    this.favourites = favourites;
  }

  public BooleanSupplier readAccess(UUID customer, boolean admin) {
    return admin ? () -> true : favourites.premiumReadAccess(customer);
  }

  public RegionalEvent detail(UUID customer, boolean admin, UUID id) {
    var access = readAccess(customer, admin);
    if (!access.getAsBoolean()) throw new Rejected(Failure.PREMIUM_REQUIRED);
    var result = store.find(id);
    if (!access.getAsBoolean()) throw new Rejected(Failure.PREMIUM_REQUIRED);
    return result
        .filter(event -> event.deletedAt() == null)
        .orElseThrow(() -> new Rejected(Failure.EVENT_NOT_FOUND));
  }

  public List<Entry> page(
      UUID customer, String city, String country, String code, String cursor, int limit) {
    if (limit < 1
        || limit > 50
        || (country != null && !country.matches("[A-Z]{2}"))
        || (code != null
            && (!code.matches("[A-Z]{2}-[A-Z]{3}")
                || country != null && !code.startsWith(country + "-")))
        || (city != null && city.isBlank())) throw new IllegalArgumentException();
    if (city != null)
      code =
          markets
              .resolve(city, country, code)
              .orElseThrow(IllegalArgumentException::new)
              .cityCode();
    UUID after = cursor == null ? null : UUID.fromString(cursor);
    if (after != null && !after.toString().equals(cursor)) throw new IllegalArgumentException();
    return store.page(customer, country, code, after, limit + 1);
  }
}
