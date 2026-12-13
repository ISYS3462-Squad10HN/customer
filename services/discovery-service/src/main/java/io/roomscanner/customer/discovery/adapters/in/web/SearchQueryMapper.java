package io.roomscanner.customer.discovery.adapters.in.web;

import io.roomscanner.customer.discovery.application.SearchProviders.Amenity;
import io.roomscanner.customer.discovery.application.SearchProviders.Category;
import io.roomscanner.customer.discovery.application.SearchProviders.Query;
import io.roomscanner.customer.discovery.application.SearchProviders.RoomType;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Maps the initial search filter subset; no HTTP route is registered here. */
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
    if (city == null || city.isBlank() || city.length() > 100) {
      throw new IllegalArgumentException("Invalid city");
    }
    if (country == null || !country.matches("[A-Z]{2}")) {
      throw new IllegalArgumentException("Invalid country");
    }
    if (cityCode != null
        && (!cityCode.matches("[A-Z]{2}-[A-Z]{3}") || !cityCode.startsWith(country + "-"))) {
      throw new IllegalArgumentException("Invalid cityCode");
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
        pageSize);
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
}
