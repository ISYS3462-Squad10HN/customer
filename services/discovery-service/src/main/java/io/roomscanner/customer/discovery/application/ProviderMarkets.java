package io.roomscanner.customer.discovery.application;

import io.roomscanner.customer.discovery.application.SearchProviders.InvalidSelection;
import io.roomscanner.customer.discovery.application.SearchProviders.Query;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/** PP room markets. Explicit registered local city links use the same PP pin as Event. */
public final class ProviderMarkets {
  private static final Map<String, String> STOCK = Map.of("JP-TYO", "Tokyo", "KR-SEL", "Seoul");

  private static final Set<String> REGISTERED =
      registered(ProviderMarkets.class.getResourceAsStream("/pp-local-event-city-directory.tsv"));

  private ProviderMarkets() {}

  static Set<String> registered(InputStream input) {
    try (input) {
      if (input == null) throw new IllegalStateException("Missing PP market directory");
      var codes = new HashSet<String>();
      for (String row : new String(input.readAllBytes(), StandardCharsets.UTF_8).lines().toList()) {
        var fields = row.split("\\t", -1);
        if (fields.length != 3
            || !fields[0].matches("(JP|KR)-[A-Z]{3}")
            || fields[1].isBlank()
            || !fields[2].equals(fields[0].startsWith("JP-") ? "Asia/Tokyo" : "Asia/Seoul")
            || !codes.add(fields[0]))
          throw new IllegalStateException("Invalid PP market directory");
      }
      if (codes.isEmpty()) throw new IllegalStateException("Empty PP market directory");
      return Set.copyOf(codes);
    } catch (IOException failure) {
      throw new IllegalStateException("Cannot load PP market directory", failure);
    }
  }

  public static boolean allows(String code, boolean testingMarkets) {
    return code != null
        && (REGISTERED.contains(code) || (testingMarkets && code.matches("(JP|KR)-[A-Z]{3}")));
  }

  public static Query resolveSearch(Query query) {
    if (query.cityCode() != null) return query;
    var matches =
        STOCK.entrySet().stream()
            .filter(entry -> entry.getKey().startsWith(query.country() + "-"))
            .filter(entry -> entry.getValue().equalsIgnoreCase(query.city()))
            .toList();
    if (matches.size() != 1) throw new InvalidSelection(InvalidSelection.Reason.LOCATION);
    var market = matches.getFirst();
    return query.withMarket(market.getValue(), market.getKey());
  }
}
