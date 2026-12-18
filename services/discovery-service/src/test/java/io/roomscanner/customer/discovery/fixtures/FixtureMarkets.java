package io.roomscanner.customer.discovery.fixtures;

import io.roomscanner.customer.discovery.application.SearchProviders.InvalidSelection;
import io.roomscanner.customer.discovery.application.SearchProviders.InvalidSelection.Reason;
import io.roomscanner.customer.discovery.application.SearchProviders.Query;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

/** Test-only CP market codes shared with the browser fixture. */
record FixtureMarkets(String code, String city, int basePrice) {
  private static final Map<String, FixtureMarkets> MARKETS = load();

  private static Map<String, FixtureMarkets> load() {
    var entries = new HashMap<String, FixtureMarkets>();
    var source = Objects.requireNonNull(FixtureMarkets.class.getResourceAsStream("/markets.tsv"));
    try (var reader = new BufferedReader(new InputStreamReader(source, StandardCharsets.UTF_8))) {
      for (String line; (line = reader.readLine()) != null; ) {
        var fields = line.split("\t");
        var market =
            new FixtureMarkets(
                fields[0], fields[1], fields.length > 6 ? Integer.parseInt(fields[6]) : 0);
        if (entries.put(market.code(), market) != null)
          throw new IllegalStateException("Duplicate market code");
      }
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    return Map.copyOf(entries);
  }

  static java.util.Collection<FixtureMarkets> all() {
    return MARKETS.values();
  }

  static FixtureMarkets get(String code) {
    return code == null ? null : MARKETS.get(code);
  }

  static FixtureMarkets resolve(Query query) {
    if (query.cityCode() != null) {
      var market = get(query.cityCode());
      if (market != null && market.matches(query)) return market;
      throw new InvalidSelection(Reason.LOCATION);
    }
    var choices =
        MARKETS.values().stream().filter(market -> market.matches(query)).limit(2).toList();
    if (choices.size() != 1) throw new InvalidSelection(Reason.LOCATION);
    return choices.getFirst();
  }

  private boolean matches(Query query) {
    return code.startsWith(query.country() + "-") && city.equalsIgnoreCase(query.city());
  }
}
