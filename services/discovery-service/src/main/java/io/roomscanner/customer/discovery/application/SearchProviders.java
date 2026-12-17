package io.roomscanner.customer.discovery.application;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.TimeoutException;

/** Delegates to one catalogue source. The source must filter before it pages. */
public final class SearchProviders {
  private final Catalogue catalogue;

  public SearchProviders(Catalogue catalogue) {
    this.catalogue = Objects.requireNonNull(catalogue);
  }

  public Page search(Query query) {
    try {
      return catalogue.findExact(query);
    } catch (TimeoutException timeout) {
      throw new SourceUnavailable(timeout);
    }
  }

  @FunctionalInterface
  public interface Catalogue {
    Page findExact(Query query) throws TimeoutException;
  }

  public record Query(
      String city,
      String country,
      String cityCode,
      String providerName,
      Set<Category> categories,
      Set<RoomType> roomTypes,
      Set<Amenity> amenities,
      int limit,
      Stay stay,
      String cursor) {
    public Query {
      categories = Set.copyOf(categories);
      roomTypes = Set.copyOf(roomTypes);
      amenities = Set.copyOf(amenities);
    }
  }

  public record Stay(
      LocalDate checkIn, LocalDate checkOut, Integer rooms, Integer adults, Integer children) {}

  public record Match(
      String id,
      String name,
      Category category,
      String city,
      String country,
      String cityCode,
      Set<RoomType> roomTypes,
      Set<Amenity> amenities,
      int availableRooms,
      BigDecimal fromPrice) {}

  /** Application projection only; not the public OpenAPI response DTO. */
  public record Page(List<Match> matches, String nextCursor) {
    public Page {
      matches = List.copyOf(matches);
    }
  }

  public enum Category {
    RESORT,
    HOTEL,
    MOTEL_HOSTEL,
    HOMESTAY
  }

  public enum RoomType {
    BUNK_BED,
    SINGLE_TWIN_BED,
    DOUBLE_BED
  }

  public enum Amenity {
    FREE_WIFI,
    KITCHEN,
    WASHING_MACHINE,
    PETS_ALLOWED
  }

  /** Stable validation categories for adapters; never infer these from exception text. */
  public static final class InvalidSearch extends IllegalArgumentException {
    public enum Reason {
      CURSOR,
      LOCATION
    }

    private final Reason reason;

    public InvalidSearch(Reason reason) {
      super("Search validation failed");
      this.reason = Objects.requireNonNull(reason);
    }

    public Reason reason() {
      return reason;
    }
  }

  /** A failed search is not a successful page with no results. */
  public static final class SourceUnavailable extends RuntimeException {
    private SourceUnavailable(TimeoutException cause) {
      super("The required catalogue did not answer in time", cause);
    }
  }
}
