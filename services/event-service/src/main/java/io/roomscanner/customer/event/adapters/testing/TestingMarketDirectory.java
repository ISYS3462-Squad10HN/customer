package io.roomscanner.customer.event.adapters.testing;

import io.roomscanner.customer.event.application.EventAdministration.MarketDirectory;
import io.roomscanner.customer.event.domain.RegionalEvent.Market;
import java.time.ZoneId;
import java.util.Optional;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

/** Canonical synthetic market from the Seoul suggestion verification contract. */
@Configuration(proxyBeanMethods = false)
@Profile("testing-fixtures")
class TestingMarketDirectory {
  private static final Market SEOUL = new Market("Seoul", "KR", "KR-SEL", ZoneId.of("Asia/Seoul"));

  @Bean
  MarketDirectory testingMarkets() {
    return (city, country, code) -> {
      if (city == null && code == null) return Optional.empty();
      if (city != null && !SEOUL.city().equalsIgnoreCase(city.strip())) return Optional.empty();
      if (country != null && !SEOUL.country().equals(country)) return Optional.empty();
      if (code != null && !SEOUL.cityCode().equals(code)) return Optional.empty();
      return Optional.of(SEOUL);
    };
  }
}
