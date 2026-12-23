package io.roomscanner.customer.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.ActiveProfiles;

/** The payment rules hold without the demo, and its helper routes disappear. */
@ActiveProfiles(value = "commerce", inheritProfiles = false)
class CommerceWithoutDemoRouteTest extends CommercePaymentRouteTest {
  @Test
  void demoHelpersAreNotRouted() throws Exception {
    var token = TestTokens.seal(TestTokens.customer(CUSTOMER, Instant.now()), new byte[32]);

    for (var path : new String[] {"../demo/partner", "../demo/recover", "../providers/a/rooms"})
      assertThat(send("GET", path, token).statusCode()).as(path).isEqualTo(404);
  }
}
