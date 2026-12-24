package io.roomscanner.customer.commerce.adapters.in;

import static org.assertj.core.api.Assertions.assertThat;

import io.roomscanner.customer.commerce.application.DeclineReason;
import java.util.Map;
import org.junit.jupiter.api.Test;

class CommerceErrorsTest {
  @Test
  void optedInReaderGetsOnlyKnownDeclineReasons() {
    var errors = new CommerceErrors(true);

    var known =
        (Map<?, ?>) errors.respond(DeclineReason.declined(DeclineReason.CARD_EXPIRED)).getBody();
    assertThat(known.get("reason")).isEqualTo(DeclineReason.CARD_EXPIRED);

    var unknown = (Map<?, ?>) errors.respond(DeclineReason.declined(null)).getBody();
    assertThat(unknown.containsKey("reason")).isFalse();
    assertThat(unknown.get("message")).isEqualTo(DeclineReason.OTHER.message());
  }
}
