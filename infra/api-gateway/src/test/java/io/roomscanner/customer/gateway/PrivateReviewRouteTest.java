package io.roomscanner.customer.gateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.when;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import reactor.core.publisher.Mono;

@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "spring.cloud.discovery.enabled=true",
      "eureka.client.enabled=false",
      "roomscanner.gateway.access-key=" + PrivateReviewRouteTest.ACCESS_KEY,
      "roomscanner.gateway.private-reviews.enabled=true",
      "roomscanner.gateway.limits.signed-in-per-minute=20",
      "roomscanner.gateway.private-reviews.secret=" + PrivateReviewRouteTest.GATEWAY
    })
class PrivateReviewRouteTest {
  static final String ACCESS_KEY = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=";
  static final String GATEWAY = "test-only-reviews-gateway-key-000000";
  private static final UUID OWNER = UUID.fromString("019af234-5100-7000-8d00-000000000002");
  private static final AtomicInteger requests = new AtomicInteger();
  private static HttpServer reviews;

  @LocalServerPort int port;
  @MockitoBean ReactiveStringRedisTemplate revocations;
  private final HttpClient browser = HttpClient.newHttpClient();

  @DynamicPropertySource
  static void discovery(DynamicPropertyRegistry properties) throws IOException {
    reviews = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    reviews.createContext(
        "/",
        exchange -> {
          try (exchange) {
            var path = exchange.getRequestURI().getPath();
            if (path.equals("/actuator/health/readiness")) {
              exchange.sendResponseHeaders(200, -1);
              return;
            }
            requests.incrementAndGet();
            var request = exchange.getRequestHeaders();
            var response = exchange.getResponseHeaders();
            response.set("X-Seen-Path", path);
            response.set(
                "X-Seen-Customer",
                request.getFirst("X-Customer-Id") == null
                    ? "absent"
                    : request.getFirst("X-Customer-Id"));
            response.set(
                "X-Seen-Trusted",
                String.valueOf(List.of(GATEWAY).equals(request.get("X-Reviews-Gateway"))));
            response.set(
                "X-Seen-Auth",
                String.valueOf(
                    request.containsKey("Authorization") || request.containsKey("Cookie")));
            exchange.getRequestBody().readAllBytes();
            exchange.sendResponseHeaders(200, -1);
          }
        });
    reviews.start();
    properties.add(
        "spring.cloud.discovery.client.simple.instances.review-service[0].uri",
        () -> "http://127.0.0.1:" + reviews.getAddress().getPort());
  }

  @AfterAll
  static void close() {
    if (reviews != null) reviews.stop(0);
  }

  @BeforeEach
  void validSession() {
    when(revocations.countExistingKeys(anyCollection())).thenReturn(Mono.just(0L));
  }

  @Test
  void forwardsOnlyPinnedOperationsUsingAuthenticatedOwnerAndNoBrowserCredentials()
      throws Exception {
    var token = TestTokens.seal(TestTokens.customer(OWNER, Instant.now()), new byte[32]);
    await()
        .atMost(Duration.ofSeconds(20))
        .untilAsserted(
            () -> assertThat(send("/api/reviews", "GET", token).statusCode()).isEqualTo(200));
    var review = "/api/reviews/019af234-5100-7000-8d00-000000000003";
    for (var operation :
        List.of(
            "GET /api/reviews",
            "POST /api/reviews",
            "GET " + review,
            "PATCH " + review,
            "DELETE " + review)) {
      var shape = operation.split(" ");
      var response = send(shape[1], shape[0], token);
      assertThat(response.statusCode()).as(operation).isEqualTo(200);
      assertThat(response.headers().firstValue("X-Seen-Path")).contains(shape[1].substring(4));
      assertThat(response.headers().firstValue("X-Seen-Customer")).contains(OWNER.toString());
      assertThat(response.headers().firstValue("X-Seen-Trusted")).contains("true");
      assertThat(response.headers().firstValue("X-Seen-Auth")).contains("false");
      assertThat(response.headers().firstValue("Cache-Control")).contains("no-store");
    }
    assertThat(send("/api/reviews", "DELETE", token).statusCode()).isEqualTo(404);
    assertThat(send("/api/reviews/feedback-options", "PATCH", token).statusCode()).isEqualTo(404);
    var publicCatalogue = send("/api/reviews/feedback-options", "GET", token);
    assertThat(publicCatalogue.statusCode()).isEqualTo(200);
    assertThat(publicCatalogue.headers().firstValue("X-Seen-Customer")).contains("absent");
    assertThat(publicCatalogue.headers().firstValue("X-Seen-Trusted")).contains("false");
    assertThat(publicCatalogue.headers().firstValue("X-Seen-Auth")).contains("false");
  }

  @Test
  void rejectsMissingAndUncheckableSessionsBeforeTheUpstream() throws Exception {
    int prior = requests.get();
    assertThat(send("/api/reviews", "POST", null).statusCode()).isEqualTo(401);
    var administrator = TestTokens.customer(OWNER, Instant.now());
    administrator.put("role", "ADMIN");
    var adminToken = TestTokens.seal(administrator, new byte[32]);
    assertThat(send("/api/reviews", "POST", adminToken).statusCode()).isEqualTo(403);
    var token = TestTokens.seal(TestTokens.customer(OWNER, Instant.now()), new byte[32]);
    when(revocations.countExistingKeys(anyCollection())).thenReturn(Mono.just(1L));
    assertThat(send("/api/reviews", "POST", token).statusCode()).isEqualTo(401);
    when(revocations.countExistingKeys(anyCollection()))
        .thenReturn(Mono.error(new IOException("fixture")));
    assertThat(send("/api/reviews", "POST", token).statusCode()).isEqualTo(503);
    assertThat(requests.get()).isEqualTo(prior);
  }

  @Test
  void sharedCustomerRateLimitRefusesBeforeAReviewWriteReachesTheUpstream() throws Exception {
    var warmup =
        TestTokens.seal(TestTokens.customer(UUID.randomUUID(), Instant.now()), new byte[32]);
    await()
        .atMost(Duration.ofSeconds(20))
        .untilAsserted(
            () -> assertThat(send("/api/reviews", "GET", warmup).statusCode()).isEqualTo(200));
    var token =
        TestTokens.seal(TestTokens.customer(UUID.randomUUID(), Instant.now()), new byte[32]);
    for (int i = 0; i < 20; i++) {
      assertThat(send("/api/reviews", "GET", token).statusCode()).isEqualTo(200);
    }
    int prior = requests.get();
    var refused = send("/api/reviews", "POST", token);
    assertThat(refused.statusCode()).isEqualTo(429);
    assertThat(refused.headers().firstValue("Retry-After")).isPresent();
    assertThat(requests.get()).isEqualTo(prior);
  }

  private HttpResponse<Void> send(String path, String method, String token) throws Exception {
    var request =
        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
            .timeout(Duration.ofSeconds(10))
            .header("X-Customer-Id", "browser-spoof")
            .header("X-Reviews-Gateway", "browser-spoof")
            .header("Cookie", "review-test=synthetic")
            .method(method, HttpRequest.BodyPublishers.noBody());
    if (token != null) request.header("Authorization", "Bearer " + token);
    return browser.send(request.build(), HttpResponse.BodyHandlers.discarding());
  }
}
