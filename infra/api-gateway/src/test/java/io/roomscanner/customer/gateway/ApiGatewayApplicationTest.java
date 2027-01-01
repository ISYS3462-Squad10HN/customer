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

@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    useMainMethod = SpringBootTest.UseMainMethod.ALWAYS)
class ApiGatewayApplicationTest {
  @LocalServerPort private int port;

  private final HttpClient client =
      HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

  @Test
  void exposesReadinessWithoutDiagnosticDetails() throws Exception {
    var response = get("/actuator/health/readiness");

    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(response.body()).contains("\"status\":\"UP\"");
    assertThat(response.body()).doesNotContain("\"components\"");
  }

  @Test
  void keepsUnimplementedApplicationRoutesClosed() throws Exception {
    var response = get("/api/v1/scaffold-unimplemented");

    assertThat(response.statusCode()).isEqualTo(404);
  }

  @Test
  void reviewGuardDoesNotEnableReviewWrites() throws Exception {
    var request =
        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/reviews"))
            .timeout(Duration.ofSeconds(5))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString("{}"))
            .build();
    assertThat(client.send(request, HttpResponse.BodyHandlers.discarding()).statusCode())
        .isEqualTo(404);
  }

  /** The shipped settings name no proxy, so nobody can pick an address with X-Forwarded-For. */
  @Test
  void countsEveryCallerByItsConnectionUntilProxiesAreNamed() throws Exception {
    for (int i = 0; i < 12; i++) {
      var request =
          HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/auth/sessions"))
              .timeout(Duration.ofSeconds(5))
              .header("Content-Type", "application/json")
              .header("X-Forwarded-For", "203.0.113." + i + ", 10.0.0.2")
              .POST(HttpRequest.BodyPublishers.ofString("{}"))
              .build();
      // No Identity runs here, so an accepted request ends in 503.
      assertThat(client.send(request, HttpResponse.BodyHandlers.discarding()).statusCode())
          .as("request %s", i + 1)
          .isEqualTo(i < 10 ? 503 : 429);
    }
  }

  @Test
  void anonymousEngagementRoutesRejectEvenBeforeSessionConfiguration() throws Exception {
    for (String path :
        java.util.List.of(
            "/api/events",
            "/api/events/favorites",
            "/api/events/00000000-0000-0000-0000-000000000001",
            "/api/notifications",
            "/api/notifications/stream",
            "/api/memberships/me")) {
      assertThat(get(path).statusCode()).as(path).isEqualTo(401);
    }
    var request =
        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/events"))
            .timeout(Duration.ofSeconds(5))
            .header("Authorization", "Bearer sample")
            .GET()
            .build();
    assertThat(client.send(request, HttpResponse.BodyHandlers.discarding()).statusCode())
        .isEqualTo(503);
  }

  private HttpResponse<String> get(String path) throws Exception {
    var request =
        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
            .timeout(Duration.ofSeconds(5))
            .GET()
            .build();

    return client.send(request, HttpResponse.BodyHandlers.ofString());
  }
}
