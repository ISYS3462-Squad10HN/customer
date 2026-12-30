package io.roomscanner.customer.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;

@ActiveProfiles(value = "commerce", inheritProfiles = false)
@TestPropertySource(
    properties = {
      "roomscanner.testing.rooms=true",
      "spring.cloud.discovery.client.simple.instances.discovery-service[0].uri=${spring.cloud.discovery.client.simple.instances.commerce-service[0].uri}"
    })
class TestingRoomRoutesTest extends CommercePaymentRouteTest {
  @Test
  void roomReadsCoexistWithSessionsAndProtectedCheckout() throws Exception {
    // Reuse the loopback echo server to inspect what reaches Discovery.
    for (var path : new String[] {"../providers/a/rooms", "../providers/a/rooms/b"}) {
      var response = send("GET", path, "synthetic");
      assertThat(response.statusCode()).as(path).isEqualTo(200);
      assertThat(response.headers().firstValue("X-Forwarded-Path")).contains(path.substring(2));
      assertThat(response.headers().firstValue("X-Seen-Customer").orElse("")).isEmpty();
      assertThat(response.headers().firstValue("X-Gateway-Check")).contains("absent");
      assertThat(response.headers().firstValue("X-Seen-Authorization")).contains("false");
      assertThat(send("POST", path, null).statusCode()).as(path).isEqualTo(404);
    }
    assertThat(send("POST", "../auth/sessions", null).statusCode()).isEqualTo(503);
    assertThat(send("GET", "../bookings", null).statusCode()).isEqualTo(401);
    assertThat(send("GET", "../memberships/me", null).statusCode()).isEqualTo(401);
  }
}
