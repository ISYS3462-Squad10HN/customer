package io.roomscanner.customer.discovery.application;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeoutException;

/** Delegates to one catalogue source. The source must filter before it pages. */
public final class SearchProviders {
  private final Catalogue catalogue;

  public SearchProviders(Catalogue catalogue) {
    this.catalogue = Objects.requireNonNull(catalogue);
  }

  public Page search(Query query) {
    try {
      return validate(query, catalogue.findExact(query));
    } catch (TimeoutException timeout) {
      throw new SourceUnavailable(timeout);
    }
  }

  private static Page validate(Query query, Page page) {
    if (page == null || page.matches().size() > query.limit()) throw new SourceUnavailable();
    String next = page.nextCursor();
    if (next != null
        && (next.isBlank()
            || next.length() > 1024
            || next.equals(query.cursor())
            || page.matches().isEmpty())) throw new SourceUnavailable();

    // Reject a bad page as a unit. Filtering it here would corrupt the owner's cursor.
    var seen = new HashSet<UUID>();
    for (var item : page.matches()) {
      if (item.id() == null
          || !item.id().matches("(?i)[a-f0-9]{8}(-[a-f0-9]{4}){3}-[a-f0-9]{12}")
          || !seen.add(UUID.fromString(item.id()))
          || item.name() == null
          || item.name().isBlank()
          || item.category() == null
          || item.roomTypes() == null
          || !query.country().equals(item.country())
          || !query.city().equalsIgnoreCase(item.city())
          || item.cityCode() == null
          || !item.cityCode().matches("[A-Z]{2}-[A-Z]{3}")
          || !item.cityCode().startsWith(query.country() + "-")
          || (query.cityCode() != null && !query.cityCode().equals(item.cityCode()))
          || item.quantity() < 0
          || item.fromPrice() == null
          || item.fromPrice().signum() < 0
          || item.fromPrice().stripTrailingZeros().scale() > 2
          || item.stockBasis() == null
          || (item.stockBasis() == StockBasis.STAY_AVAILABILITY && query.stay().checkIn() == null))
        throw new SourceUnavailable();
    }
    return page;
  }

  public static final String FULL_TEXT = "FULL_TEXT_V1";

  /** A dedicated PP port. An exact-only reader must never serve this request. */
  @FunctionalInterface
  public interface FullText {
    RankedReply search(Query query) throws TimeoutException;
  }

  public record RankedReply(String matchMode, Page page) {}

  public static Page searchFullText(Query query, FullText provider) {
    if (!Set.of("JP", "KR").contains(query.country()) || query.cityCode() == null)
      throw new InvalidSelection(InvalidSelection.Reason.LOCATION);
    if (provider == null) throw new SourceUnavailable();
    try {
      var reply = provider.search(query);
      if (reply == null || !FULL_TEXT.equals(reply.matchMode())) throw new SourceUnavailable();
      return validate(query, reply.page());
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

    public Query withMarket(String displayName, String code) {
      return new Query(
          displayName,
          country,
          code,
          providerName,
          categories,
          roomTypes,
          amenities,
          limit,
          stay,
          cursor);
    }
  }

  public record Stay(
      LocalDate checkIn, LocalDate checkOut, Integer rooms, Integer adults, Integer children) {}

  public enum StockBasis {
    CATALOGUE,
    STAY_AVAILABILITY
  }

  public static final class InvalidSelection extends IllegalArgumentException {
    public enum Reason {
      LOCATION,
      CURSOR,
      PARTY,
      STAY,
      REQUEST
    }

    private final Reason reason;

    public InvalidSelection(Reason reason) {
      super(reason.name());
      this.reason = reason;
    }

    public Reason reason() {
      return reason;
    }
  }

  public record Match(
      String id,
      String name,
      Category category,
      String city,
      String country,
      String cityCode,
      Set<RoomType> roomTypes,
      Set<Amenity> amenities,
      StockBasis stockBasis,
      int quantity,
      BigDecimal fromPrice,
      ProviderRating rating) {
    public Match(
        String id,
        String name,
        Category category,
        String city,
        String country,
        String cityCode,
        Set<RoomType> roomTypes,
        Set<Amenity> amenities,
        StockBasis stockBasis,
        int quantity,
        BigDecimal fromPrice) {
      this(
          id,
          name,
          category,
          city,
          country,
          cityCode,
          roomTypes,
          amenities,
          stockBasis,
          quantity,
          fromPrice,
          null);
    }
  }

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

  /** A failed search is not a successful page with no results. */
  public static final class SourceUnavailable extends RuntimeException {
    public SourceUnavailable() {
      super("Invalid catalogue reply");
    }

    private SourceUnavailable(TimeoutException cause) {
      super("The required catalogue did not answer in time", cause);
    }
  }
}
