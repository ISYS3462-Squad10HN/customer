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
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "spring.cloud.discovery.enabled=true",
      "eureka.client.enabled=false",
      "discovery.catalogue.enabled=true"
    })
class ReviewFeedbackRouteTest {
  private static final String PUBLIC_PATH = "/api/reviews/feedback-options";
  private static final String BODY = "{\"SERVICE\":{}}";
  private static final String EMPTY = "{\"items\":[],\"nextCursor\":null,\"hasMore\":false}";
  private static final String INVALID =
      "{\"code\":\"VALIDATION_FAILED\",\"traceId\":\"invalid-fixture\"}";
  private static final String UNAVAILABLE =
      "{\"code\":\"SEARCH_UNAVAILABLE\",\"traceId\":\"source-fixture\"}";
  private static final AtomicBoolean FIRST_SLOW = new AtomicBoolean(true);
  private static final CountDownLatch RELEASE_SLOW = new CountDownLatch(1);
  private static final java.util.concurrent.ExecutorService EXECUTOR =
      Executors.newVirtualThreadPerTaskExecutor();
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
    EXECUTOR.shutdownNow();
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
  void forwardsPublicRoomListAndDetailWithoutBrowserCredentials() throws Exception {
    String list = "/api/providers/01a1f640-bc00-7cf6-bcad-121d5cd73070/rooms?cityCode=JP-TYO";
    String detail = "/api/providers/01a1f640-bc00-7cf6-bcad-121d5cd73070/rooms/room-1";
    for (String path : new String[] {list, detail}) {
      await()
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
    }
    assertThat(send(request("/api/providers/one/rooms/two/internal").GET()).statusCode())
        .isEqualTo(404);
  }

  @Test
  void readyDiscoveryTimeoutReturnsTypedUnavailableAndHealthyRetrySucceeds() throws Exception {
    String path = "/api/providers/search?city=Slow";
    await()
        .atMost(Duration.ofSeconds(25))
        .untilAsserted(() -> assertEmpty(send(request("/api/providers/search?city=Empty").GET())));
    try {
      var response = send(request(path).timeout(Duration.ofSeconds(9)).GET());
      var body = new JsonMapper().readTree(response.body());
      assertThat(response.statusCode()).isEqualTo(503);
      assertThat(body.path("code").asText()).isEqualTo("SEARCH_UNAVAILABLE");
      assertThat(body.path("traceId").asText()).matches("[a-f0-9-]{36}");
      assertThat(response.headers().firstValue("Cache-Control")).contains("no-store");
    } finally {
      RELEASE_SLOW.countDown();
    }
    assertEmpty(send(request(path).GET()));
  }

  @Test
  void localExactProviderCanReplyAfterDefaultFiveSecondGatewayDeadline() throws Exception {
    await()
        .atMost(Duration.ofSeconds(25))
        .untilAsserted(() -> assertEmpty(send(request("/api/providers/search?city=Empty").GET())));
    // Recovery after multiple lost replies should still reach the browser before its 10s deadline.
    assertEmpty(
        send(
            request("/api/providers/search?city=Tokyo&country=JP&q=slow-retry")
                .header("Authorization", "Bearer fixture")
                .header("Cookie", "sid=fixture")
                .timeout(Duration.ofSeconds(10))
                .GET()));
  }

  @Test
  void preservesEmptyValidationAndTypedDiscoveryErrors() throws Exception {
    await()
        .atMost(Duration.ofSeconds(25))
        .untilAsserted(() -> assertEmpty(send(request("/api/providers/search?city=Empty").GET())));
    var invalid = send(request("/api/providers/search?city=Invalid").GET());
    assertThat(invalid.statusCode()).isEqualTo(400);
    assertThat(invalid.body()).isEqualTo(INVALID);
    var unavailable = send(request("/api/providers/search?city=Unavailable").GET());
    assertThat(unavailable.statusCode()).isEqualTo(503);
    assertThat(unavailable.body()).isEqualTo(UNAVAILABLE);
  }

  private static void assertEmpty(HttpResponse<String> response) {
    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(response.body()).isEqualTo(EMPTY);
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
      server.setExecutor(EXECUTOR);
      server.createContext(
          "/providers/",
          exchange -> {
            try (exchange) {
              var headers = exchange.getRequestHeaders();
              if (headers.containsKey("Authorization") || headers.containsKey("Cookie")) {
                exchange.sendResponseHeaders(400, -1);
                return;
              }
              String query = exchange.getRequestURI().getRawQuery();
              if ("city=Slow".equals(query) && FIRST_SLOW.compareAndSet(true, false)) {
                try {
                  RELEASE_SLOW.await(12, TimeUnit.SECONDS);
                } catch (InterruptedException interrupted) {
                  Thread.currentThread().interrupt();
                  return;
                }
              }
              int status = 200;
              String payload = exchange.getRequestURI().toString();
              if ("city=Tokyo&country=JP&q=slow-retry".equals(query)) {
                try {
                  Thread.sleep(5600);
                } catch (InterruptedException interrupted) {
                  Thread.currentThread().interrupt();
                  return;
                }
                payload = EMPTY;
              } else if ("city=Slow".equals(query) || "city=Empty".equals(query)) {
                payload = EMPTY;
              } else if ("city=Invalid".equals(query)) {
                status = 400;
                payload = INVALID;
              } else if ("city=Unavailable".equals(query)) {
                status = 503;
                payload = UNAVAILABLE;
              }
              byte[] body = payload.getBytes(StandardCharsets.UTF_8);
              exchange.sendResponseHeaders(status, body.length);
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
