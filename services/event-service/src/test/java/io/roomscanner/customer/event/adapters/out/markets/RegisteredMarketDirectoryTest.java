package io.roomscanner.customer.event.adapters.out.markets;

import static org.assertj.core.api.Assertions.*;

import java.util.List;
import org.junit.jupiter.api.Test;

class RegisteredMarketDirectoryTest {
  private static final String CITIES =
      """
  [
    {"cityCode":"VN-HAN","countryCode":"VN","name":"Hanoi","squadCode":"SQUAD-9","timeZone":"Asia/Ho_Chi_Minh"},
    {"cityCode":"TH-BKK","countryCode":"TH","name":"Bangkok","squadCode":"SQUAD-9","timeZone":"Asia/Bangkok"},
    {"cityCode":"FR-PAR","countryCode":"FR","name":"Paris","squadCode":"SQUAD-4","timeZone":"Europe/Paris"},
    {"cityCode":"DE-BER","countryCode":"DE","name":"Berlin","squadCode":"SQUAD-4","timeZone":"Europe/Berlin"}
  ]
  """;

  @Test
  void sharedCitiesRequireAnExplicitMatchingRegistration() {
    var directory = new RegisteredMarketDirectory(CITIES);
    for (String code : List.of("KR-SEL", "JP-TYO", "VN-HAN", "TH-BKK", "FR-PAR", "DE-BER"))
      assertThat(directory.resolve(null, null, code)).isPresent();
    assertThat(directory.resolve("paris", "FR", null).orElseThrow().timeZone().getId())
        .isEqualTo("Europe/Paris");
    assertThat(directory.resolve("Berlin", "FR", "FR-PAR")).isEmpty();
    assertThat(new RegisteredMarketDirectory("[]").resolve("Hanoi", "VN", "VN-HAN")).isEmpty();
    var ambiguous = new RegisteredMarketDirectory(CITIES.replace("Berlin", "Paris"));
    assertThat(ambiguous.resolve("Paris", null, null)).isEmpty();
  }

  @Test
  void invalidRegistryCannotPartiallyLoad() {
    for (String bad :
        List.of(
            "{}",
            CITIES.replace("VN-HAN", "VN-HANOI"),
            CITIES.replace("VN-HAN", "TH-BKK"),
            CITIES.replace("SQUAD-4", "SQUAD-9"),
            CITIES.replace("Europe/Paris", "Bad/Zone"),
            CITIES.replace("Asia/Bangkok", "UTC"),
            CITIES.replace("Hanoi", " "),
            CITIES.replace("Hanoi", "X".repeat(101)),
            CITIES.replace("DE-BER", "FR-PAR").replace("DE", "FR")))
      assertThatThrownBy(() -> new RegisteredMarketDirectory(bad))
          .isInstanceOf(IllegalArgumentException.class);
  }
}
