package io.roomscanner.customer.event.adapters.testing;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.ZoneId;
import org.junit.jupiter.api.Test;

class TestingMarketDirectoryTest {
  @Test
  void resolvesOnlyTheDocumentedSeoulMarket() {
    var markets = new TestingMarketDirectory().testingMarkets();
    var seoul = markets.resolve(" Seoul ", "KR", "KR-SEL").orElseThrow();
    assertThat(seoul.timeZone()).isEqualTo(ZoneId.of("Asia/Seoul"));
    assertThat(markets.resolve(null, "KR", "KR-SEL")).contains(seoul);
    assertThat(markets.resolve("Seoul", "JP", "KR-SEL")).isEmpty();
    assertThat(markets.resolve("Busan", "KR", "KR-SEL")).isEmpty();
    assertThat(markets.resolve(null, null, null)).isEmpty();
  }
}
