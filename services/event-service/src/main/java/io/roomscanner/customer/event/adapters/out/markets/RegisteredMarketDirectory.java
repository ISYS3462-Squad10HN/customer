package io.roomscanner.customer.event.adapters.out.markets;

import io.roomscanner.customer.event.application.EventAdministration.MarketDirectory;
import io.roomscanner.customer.event.domain.RegionalEvent.Market;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/** Local Provider stock plus reviewed PMS city registrations for catalogue reads. */
@Component
public final class RegisteredMarketDirectory implements MarketDirectory {
  private static final List<Market> LOCAL =
      List.of(
          new Market("Seoul", "KR", "KR-SEL", ZoneId.of("Asia/Seoul")),
          new Market("Tokyo", "JP", "JP-TYO", ZoneId.of("Asia/Tokyo")));

  private static final Map<String, String> OWNERS =
      Map.of("VN", "SQUAD-9", "TH", "SQUAD-9", "FR", "SQUAD-4", "DE", "SQUAD-4");
  private final List<Market> registered;

  /** Use only the reviewed public PMS-API-01 items provided at startup. */
  public RegisteredMarketDirectory(@Value("${roomscanner.event.pms-markets:[]}") String snapshot) {
    var items =
        JsonMapper.builder()
            .enable(
                DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
                DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY)
            .build()
            .readTree(snapshot);
    if (!items.isArray()) throw invalid();
    var markets = new ArrayList<>(LOCAL);
    var seen = new HashSet<String>();
    var zones = ZoneId.getAvailableZoneIds();
    for (var item : items) {
      String code = item.path("cityCode").asString("");
      String country = item.path("countryCode").asString("");
      String name = item.path("name").asString("");
      String zone = item.path("timeZone").asString("");
      String owner = item.path("squadCode").asString("");
      if (!code.matches("[A-Z]{2}-[A-Z]{3}")
          || !code.startsWith(country + "-")
          || !owner.equals(OWNERS.get(country))
          || !seen.add(code)
          || !item.path("name").isString()
          || name.isBlank()
          || !name.equals(name.strip())
          || name.codePointCount(0, name.length()) > 100
          || !zone.contains("/")
          || !zones.contains(zone)) throw invalid();
      markets.add(new Market(name, country, code, ZoneId.of(zone)));
    }
    registered = List.copyOf(markets);
  }

  private static IllegalArgumentException invalid() {
    return new IllegalArgumentException("Invalid registered event market snapshot");
  }

  /** Registration alone does not provide a dated suggestion route. */
  public static boolean supportsSuggestions(Market market) {
    return LOCAL.contains(market);
  }

  public static boolean localDestination(String city, String country, String code) {
    return LOCAL.stream()
        .anyMatch(
            m -> m.cityCode().equals(code) && m.country().equals(country) && m.city().equals(city));
  }

  @Override
  public Optional<Market> resolve(String city, String country, String code) {
    if (city == null && code == null) return Optional.empty();
    var matches =
        registered.stream()
            .filter(m -> city == null || m.city().equalsIgnoreCase(city.strip()))
            .filter(m -> country == null || m.country().equals(country))
            .filter(m -> code == null || m.cityCode().equals(code))
            .toList();
    return matches.size() == 1 ? Optional.of(matches.getFirst()) : Optional.empty();
  }
}
