package io.roomscanner.customer.event.adapters.testing;

import static org.assertj.core.api.Assertions.assertThat;

import io.roomscanner.customer.event.application.EventAdministration.MarketDirectory;
import java.time.ZoneId;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.test.context.support.TestPropertySourceUtils;

class TestingMarketDirectoryTest {
  @Test
  void testingOverlayUsesOnlyLocalAndReviewedMarkets() {
    for (boolean configured : new boolean[] {false, true}) {
      try (var context = new AnnotationConfigApplicationContext()) {
        context.getEnvironment().setActiveProfiles("local", "testing-fixtures");
        String paris =
            """
          [{"cityCode":"FR-PAR","countryCode":"FR","name":"Paris","squadCode":"SQUAD-4","timeZone":"Europe/Paris"}]
          """;
        TestPropertySourceUtils.addInlinedPropertiesToEnvironment(
            context,
            "roomscanner.event.pms-markets=" + (configured ? paris.strip() : "[]"),
            "VITE_TESTING_MARKETS=true");
        context.scan(
            "io.roomscanner.customer.event.adapters.testing",
            "io.roomscanner.customer.event.adapters.out.markets");
        context.refresh();
        var markets = context.getBean(MarketDirectory.class);
        var seoul = markets.resolve(" Seoul ", "KR", "KR-SEL").orElseThrow();
        assertThat(seoul.timeZone()).isEqualTo(ZoneId.of("Asia/Seoul"));
        assertThat(markets.resolve(null, "KR", "KR-SEL")).contains(seoul);
        assertThat(markets.resolve("Seoul", "JP", "KR-SEL")).isEmpty();
        assertThat(markets.resolve("Busan", "KR", "KR-SEL")).isEmpty();
        assertThat(markets.resolve(null, null, null)).isEmpty();
        assertThat(markets.resolve("Tokyo", "JP", "JP-TYO").orElseThrow().timeZone())
            .isEqualTo(ZoneId.of("Asia/Tokyo"));
        assertThat(markets.resolve("Paris", "FR", "FR-PAR").isPresent()).isEqualTo(configured);
        assertThat(markets.resolve("Hanoi", "VN", "VN-HAN")).isEmpty();
        assertThat(markets.resolve("Kyoto", "JP", "JP-KYO")).isPresent();
      }
    }
  }
}
