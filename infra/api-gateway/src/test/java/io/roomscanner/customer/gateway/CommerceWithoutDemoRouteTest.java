package io.roomscanner.customer.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.ActiveProfiles;

/** The payment rules hold without the demo, and its helper routes disappear. */
@ActiveProfiles(value = "commerce", inheritProfiles = false)
class CommerceWithoutDemoRouteTest extends CommercePaymentRouteTest {
  @Test
  void customerRoutesNeedASession() throws Exception {
    for (var path :
        new String[] {"../booking-quotes", "../bookings", "../bookings/a", "../memberships/me"})
      assertThat(send("GET", path, null).statusCode()).as(path).isEqualTo(401);
  }

  @Test
  void identitySessionsAreRouted() throws Exception {
    // No Identity instance is registered here: a missing route would answer 404 instead.
    for (var path :
        new String[] {"../auth/sessions", "../auth/sessions/current", "../auth/tokens/refresh"})
      assertThat(send("POST", path, null).statusCode()).as(path).isEqualTo(503);
  }

  @Test
  void demoHelpersAreNotRouted() throws Exception {
    var token = TestTokens.seal(TestTokens.customer(CUSTOMER, Instant.now()), new byte[32]);

    for (var path : new String[] {"../demo/partner", "../demo/recover", "../providers/a/rooms"})
      assertThat(send("GET", path, token).statusCode()).as(path).isEqualTo(404);
  }
}
