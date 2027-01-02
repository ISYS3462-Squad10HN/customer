package io.roomscanner.customer.event.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.roomscanner.customer.event.domain.RegionalEvent.Market;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.ZoneId;
import java.util.HexFormat;
import java.util.List;
import org.junit.jupiter.api.Test;

class LocalEventMarketProjectionTest {
  @Test
  void exactReviewedProviderProjectionAndRepresentativeLocalCities() throws Exception {
    try (var input = Market.class.getResourceAsStream("/local-event-city-directory.tsv")) {
      assertThat(input).isNotNull();
      assertThat(
              HexFormat.of()
                  .formatHex(MessageDigest.getInstance("SHA-256").digest(input.readAllBytes())))
          .isEqualTo("735fe1080b7416717a2c43bea1b0e4c3426a674eb107bad191c9a51c0a5f9fcf");
    }
    var markets = Market.localMarkets();
    assertThat(markets).hasSize(1978);
    assertThat(markets.values().stream().filter(m -> m.country().equals("JP"))).hasSize(1742);
    assertThat(markets.values().stream().filter(m -> m.country().equals("KR"))).hasSize(236);
    for (String code : List.of("JP-OSA", "JP-KYO", "KR-PUS", "KR-CJU")) {
      var m = markets.get(code);
      assertThat(m.supportsLocalSuggestions()).isTrue();
      assertThat(
              new Market(m.city(), m.country(), code, ZoneId.of("UTC")).supportsLocalSuggestions())
          .isFalse();
    }
    assertThat(markets.get("JP-CVY").city()).isEqualTo(markets.get("JP-CVZ").city());
    assertThat(markets).doesNotContainKeys("JP-ZZZ", "VN-HAN", "TH-BKK", "FR-PAR", "DE-BER");
  }

  @Test
  void missingMalformedDuplicateAndUnreadableProjectionFailsClosed() {
    String valid = "JP-OSA\tOsaka\n";
    assertThat(Market.loadLocal(bytes(valid))).containsOnlyKeys("JP-OSA");
    for (String invalid :
        List.of(
            "",
            "JP-OSA",
            valid + valid,
            "VN-HAN\tHanoi",
            "JP-OSA\t Osaka",
            "JP-OSA\t",
            "JP-OSA\t" + "X".repeat(101))) {
      assertThatThrownBy(() -> Market.loadLocal(bytes(invalid)))
          .isInstanceOf(IllegalStateException.class);
    }
    assertThatThrownBy(() -> Market.loadLocal(null)).isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(
            () ->
                Market.loadLocal(
                    new InputStream() {
                      @Override
                      public int read() throws IOException {
                        throw new IOException("unreadable");
                      }
                    }))
        .isInstanceOf(UncheckedIOException.class)
        .hasCauseInstanceOf(IOException.class);
  }

  private static InputStream bytes(String text) {
    return new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8));
  }
}
