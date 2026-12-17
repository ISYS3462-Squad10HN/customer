package io.roomscanner.customer.discovery.adapters.in.web;

import io.roomscanner.customer.discovery.application.SearchProviders.Amenity;
import io.roomscanner.customer.discovery.application.SearchProviders.Category;
import io.roomscanner.customer.discovery.application.SearchProviders.Query;
import io.roomscanner.customer.discovery.application.SearchProviders.RoomType;
import io.roomscanner.customer.discovery.application.SearchProviders.Stay;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.springframework.util.MultiValueMap;

/** Validates and translates browser search parameters before calling the use case. */
public final class SearchQueryMapper {
  private SearchQueryMapper() {}

  public static Query map(
      String city,
      String country,
      String cityCode,
      String q,
      List<String> categories,
      List<String> roomTypes,
      List<String> amenities,
      Integer limit) {
    return map(
        city,
        country,
        cityCode,
        q,
        categories,
        roomTypes,
        amenities,
        limit,
        new Stay(null, null, null, null, null),
        null);
  }

  static Query fromRequest(MultiValueMap<String, String> params) {
    String checkIn = one(params, "checkInDate");
    String checkOut = one(params, "checkOutDate");
    LocalDate arrival = checkIn == null ? null : LocalDate.parse(checkIn);
    LocalDate departure = checkOut == null ? null : LocalDate.parse(checkOut);
    if ((arrival == null) != (departure == null)
        || (arrival != null && !departure.isAfter(arrival))) {
      throw new IllegalArgumentException("Invalid stay dates");
    }
    var stay =
        new Stay(
            arrival,
            departure,
            integer(params, "roomQuantity", 1, 20),
            integer(params, "adults", 1, 30),
            integer(params, "children", 0, 30));
    String cursor = one(params, "cursor");
    if (cursor != null && (cursor.isBlank() || cursor.length() > 1024)) {
      throw invalidCursor();
    }
    return map(
        one(params, "city"),
        one(params, "country"),
        one(params, "cityCode"),
        one(params, "q"),
        params.get("categories"),
        params.get("roomTypes"),
        params.get("amenities"),
        integer(params, "limit", 1, 50),
        stay,
        cursor);
  }

  private static String one(MultiValueMap<String, String> params, String name) {
    var values = params.get(name);
    if (values == null) return null;
    if (values.size() != 1) {
      if (name.equals("cursor")) throw invalidCursor();
      if (Set.of("city", "country", "cityCode").contains(name)) throw invalidLocation(name);
      throw new IllegalArgumentException("Repeated " + name);
    }
    return values.getFirst();
  }

  private static Integer integer(
      MultiValueMap<String, String> params, String name, int min, int max) {
    String raw = one(params, name);
    if (raw == null) return null;
    int value = Integer.parseInt(raw);
    if (value < min || value > max) throw new IllegalArgumentException("Invalid " + name);
    return value;
  }

  private static Query map(
      String city,
      String country,
      String cityCode,
      String q,
      List<String> categories,
      List<String> roomTypes,
      List<String> amenities,
      Integer limit,
      Stay stay,
      String cursor) {
    if (city == null || city.isBlank() || city.length() > 100) {
      throw invalidLocation("city");
    }
    if (country == null || !country.matches("[A-Z]{2}")) {
      throw invalidLocation("country");
    }
    if (cityCode != null
        && (!cityCode.matches("[A-Z]{2}-[A-Z]{3}") || !cityCode.startsWith(country + "-"))) {
      throw invalidLocation("cityCode");
    }
    if (q != null && q.length() > 100) {
      throw new IllegalArgumentException("Invalid q");
    }
    int pageSize = limit == null ? 10 : limit;
    if (pageSize < 1 || pageSize > 50) {
      throw new IllegalArgumentException("Invalid limit");
    }
    String name = q == null || q.isBlank() ? null : q.strip();
    return new Query(
        city.strip(),
        country,
        cityCode,
        name,
        parse(Category.class, categories),
        parse(RoomType.class, roomTypes),
        parse(Amenity.class, amenities),
        pageSize,
        stay,
        cursor);
  }

  private static <E extends Enum<E>> Set<E> parse(Class<E> type, List<String> values) {
    if (values == null) {
      return Set.of();
    }
    Set<E> result = new HashSet<>();
    for (String value : values) {
      if (value == null) {
        throw new IllegalArgumentException("Missing " + type.getSimpleName());
      }
      result.add(Enum.valueOf(type, value));
    }
    return result;
  }

  public static InvalidSearchParameter invalidCursor() {
    return new InvalidSearchParameter("cursor", "ERR_INVALID_CURSOR");
  }

  public static InvalidSearchParameter invalidLocation(String field) {
    return new InvalidSearchParameter(field, "ERR_INVALID_LOCATION");
  }

  public static final class InvalidSearchParameter extends IllegalArgumentException {
    private final String field;
    private final String issue;

    public InvalidSearchParameter(String field, String issue) {
      super("Invalid " + field);
      this.field = field;
      this.issue = issue;
    }

    public String field() {
      return field;
    }

    public String issue() {
      return issue;
    }
  }
}
