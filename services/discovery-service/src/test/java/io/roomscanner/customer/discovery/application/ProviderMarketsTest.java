package io.roomscanner.customer.discovery.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;

class ProviderMarketsTest {
  @Test
  void invalidOrUnreadablePinnedDirectoryNeverPartiallyLoads() {
    String valid = "JP-OSA\tOsaka\tAsia/Tokyo\n";
    assertThat(ProviderMarkets.registered(bytes(valid))).containsExactly("JP-OSA");
    for (String invalid :
        List.of(
            "",
            "JP-OSA",
            valid + valid,
            "VN-HAN\tHanoi\tAsia/Ho_Chi_Minh",
            "JP-OSA\t\tAsia/Tokyo",
            "JP-OSA\tOsaka\tAsia/Seoul")) {
      assertThatThrownBy(() -> ProviderMarkets.registered(bytes(invalid)))
          .isInstanceOf(IllegalStateException.class);
    }
    assertThatThrownBy(() -> ProviderMarkets.registered(null))
        .isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(
            () ->
                ProviderMarkets.registered(
                    new InputStream() {
                      @Override
                      public int read() throws IOException {
                        throw new IOException("unreadable");
                      }
                    }))
        .isInstanceOf(IllegalStateException.class)
        .hasCauseInstanceOf(IOException.class);
  }

  private static InputStream bytes(String text) {
    return new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8));
  }
}
