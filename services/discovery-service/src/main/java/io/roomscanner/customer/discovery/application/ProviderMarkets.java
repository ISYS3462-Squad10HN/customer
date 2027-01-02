package io.roomscanner.customer.discovery.application;

import io.roomscanner.customer.discovery.application.SearchProviders.InvalidSelection;
import io.roomscanner.customer.discovery.application.SearchProviders.Query;
import java.util.Map;

/** PP room markets. Expanded codes are accepted only in the Testing image. */
public final class ProviderMarkets {
  private static final Map<String, String> STOCK = Map.of("JP-TYO", "Tokyo", "KR-SEL", "Seoul");

  private ProviderMarkets() {}

  public static boolean allows(String code, boolean testingMarkets) {
    return code != null
        && (STOCK.containsKey(code) || (testingMarkets && code.matches("(JP|KR)-[A-Z]{3}")));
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
