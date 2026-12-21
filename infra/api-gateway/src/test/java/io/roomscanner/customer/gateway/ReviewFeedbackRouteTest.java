package io.roomscanner.customer.gateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {"spring.cloud.discovery.enabled=true", "eureka.client.enabled=false"})
class ReviewFeedbackRouteTest {
  private static final String PUBLIC_PATH = "/api/reviews/feedback-options";
  private static final String BODY = "{\"SERVICE\":{}}";
  private static final HttpServer REVIEWS = startReviews();

  @LocalServerPort private int port;
  private final HttpClient client =
      HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();

  @DynamicPropertySource
  static void configureDiscovery(DynamicPropertyRegistry registry) {
    registry.add(
        "spring.cloud.discovery.client.simple.instances.discovery-service[0].uri",
        () -> "http://127.0.0.1:" + REVIEWS.getAddress().getPort());
    registry.add(
        "spring.cloud.discovery.client.simple.instances.review-service[0].uri",
        () -> "http://127.0.0.1:" + REVIEWS.getAddress().getPort());
  }

  @AfterAll
  static void stopReviews() {
    REVIEWS.stop(0);
  }

  @Test
  void forwardsOnlyPublicSearchAndPreservesOpaqueQuery() throws Exception {
    String path =
        "/api/providers/search?city=Tokyo&cursor=a%2Bb%2F%3D&amenities=KITCHEN&amenities=FREE_WIFI";
    await()
        .ignoreException(java.net.http.HttpTimeoutException.class)
        .atMost(Duration.ofSeconds(25))
        .untilAsserted(
            () -> {
              var result =
                  send(
                      request(path)
                          .header("Authorization", "Bearer fixture")
                          .header("Cookie", "sid=fixture")
                          .GET());
              assertThat(result.statusCode()).isEqualTo(200);
              assertThat(result.body()).isEqualTo(path.substring(4));
            });
    assertThat(send(request(path).POST(HttpRequest.BodyPublishers.noBody())).statusCode())
        .isEqualTo(404);
    assertThat(send(request("/api/providers/search/internal").GET()).statusCode()).isEqualTo(404);
  }

  @Test
  void routesThePublicCatalogueWithoutForwardingBrowserCredentials() throws Exception {
    await()
        .atMost(Duration.ofSeconds(12))
        .untilAsserted(() -> assertCatalogue(send(request(PUBLIC_PATH).GET())));
    assertCatalogue(
        send(
            request(PUBLIC_PATH)
                .header("Authorization", "Bearer fixture")
                .header("Cookie", "session=fixture")
                .GET()));
  }

  @Test
  void keepsOtherMethodsAndReviewPathsClosed() throws Exception {
    assertThat(send(request(PUBLIC_PATH).POST(HttpRequest.BodyPublishers.noBody())).statusCode())
        .isEqualTo(404);
    assertThat(send(request("/api/reviews/abc").GET()).statusCode()).isEqualTo(404);
    assertThat(send(request(PUBLIC_PATH + "/extra").GET()).statusCode()).isEqualTo(404);
  }

  private static void assertCatalogue(HttpResponse<String> response) {
    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(response.headers().firstValue("Content-Type")).contains("application/json");
    assertThat(response.body()).isEqualTo(BODY);
  }

  private HttpRequest.Builder request(String path) {
    return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
        .timeout(Duration.ofSeconds(6));
  }

  private HttpResponse<String> send(HttpRequest.Builder request) throws Exception {
    return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
  }

  private static HttpServer startReviews() {
    try {
      var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
      server.createContext(
          "/providers/search",
          exchange -> {
            try (exchange) {
              var headers = exchange.getRequestHeaders();
              if (headers.containsKey("Authorization") || headers.containsKey("Cookie")) {
                exchange.sendResponseHeaders(400, -1);
                return;
              }
              byte[] body = exchange.getRequestURI().toString().getBytes(StandardCharsets.UTF_8);
              exchange.sendResponseHeaders(200, body.length);
              exchange.getResponseBody().write(body);
            }
          });
      server.createContext(
          "/actuator/health/readiness",
          exchange -> {
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
          });
      server.createContext(
          "/reviews/feedback-options",
          exchange -> {
            var requestHeaders = exchange.getRequestHeaders();
            if (requestHeaders.containsKey("Authorization")
                || requestHeaders.containsKey("Cookie")) {
              exchange.sendResponseHeaders(400, -1);
              exchange.close();
              return;
            }
            byte[] body = BODY.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            try (var output = exchange.getResponseBody()) {
              output.write(body);
            }
          });
      server.start();
      return server;
    } catch (IOException error) {
      throw new UncheckedIOException(error);
    }
  }
}
