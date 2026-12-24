package io.roomscanner.customer.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.ActiveProfiles;

@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "roomscanner.gateway.access-key=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
      "GATEWAY_COMMERCE_SECRET=synthetic-test"
    })
@ActiveProfiles("commerce-demo")
class CommerceDemoRoutesTest {
  @LocalServerPort private int port;

  private final HttpClient client =
      HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

  @Test
  void commerceRoutesRefuseASpoofedCustomerWithoutASession() throws Exception {
    for (String path : new String[] {"/api/bookings", "/api/memberships/me", "/api/demo/partner"}) {
      var response =
          send(
              HttpRequest.newBuilder(uri(path))
                  .header("X-Customer-Id", "019af234-5100-7000-8d00-00000000000a")
                  .GET());

      assertThat(response.statusCode()).as(path).isEqualTo(401);
      assertThat(response.body()).contains("\"code\":\"UNAUTHORIZED\"");
    }
  }

  @Test
  void encodedPathSegmentsAreRefusedBeforeAnyRoute() throws Exception {
    // A service would decode these after the gateway matched the route, e.g. reaching the webhook
    // through /api/bookings/** or a sibling path through a single-segment wildcard.
    for (String path :
        new String[] {
          "/api/bookings/%2e%2e/webhooks/payments/stripe",
          "/api/bookings/%2E%2E/x",
          "/api/bookings/a%2fb",
          "/api/bookings/a%5Cb",
          "/api/bookings/x;jsessionid=1",
          "/api/providers/%2e%2e/rooms/x"
        }) {
      var response = send(HttpRequest.newBuilder(uri(path)).GET());

      assertThat(response.statusCode()).as(path).isEqualTo(400);
    }
  }

  private URI uri(String path) {
    return URI.create("http://127.0.0.1:" + port + path);
  }

  private HttpResponse<String> send(HttpRequest.Builder request) throws Exception {
    return client.send(
        request.timeout(Duration.ofSeconds(10)).build(), HttpResponse.BodyHandlers.ofString());
  }
}
