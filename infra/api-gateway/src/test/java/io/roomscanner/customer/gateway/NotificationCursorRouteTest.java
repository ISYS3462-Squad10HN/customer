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
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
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

/** Real default-profile routes with synthetic service endpoints and disposable sessions. */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "spring.cloud.discovery.enabled=true",
      "eureka.client.enabled=false",
      "roomscanner.gateway.access-key=" + CommercePaymentRouteTest.ACCESS_KEY
    })
class NotificationCursorRouteTest {
  private static final UUID CUSTOMER = UUID.randomUUID();
  private static final UUID EVENT = UUID.randomUUID();
  private static final String STALE = UUID.randomUUID().toString();
  private static final String SECRET = UUID.randomUUID().toString();
  private static final AtomicInteger SEEN = new AtomicInteger();
  private static final List<HttpServer> UPSTREAMS = new java.util.ArrayList<>();
  @LocalServerPort int port;
  @MockitoBean ReactiveStringRedisTemplate revocations;

  @DynamicPropertySource
  static void fixture(DynamicPropertyRegistry properties) throws IOException {
    for (var service :
        List.of(
            "event-service",
            "notification-service",
            "commerce-service",
            "identity-service",
            "discovery-service")) {
      var upstream = fixtureServer(service);
      UPSTREAMS.add(upstream);
      properties.add(
          "spring.cloud.discovery.client.simple.instances." + service + "[0].uri",
          () -> "http://127.0.0.1:" + upstream.getAddress().getPort());
    }
    properties.add("GATEWAY_COMMERCE_SECRET", () -> SECRET);
    properties.add("GATEWAY_EVENT_SECRET", () -> "event-fixture-secret");
    properties.add("GATEWAY_NOTIFICATION_SECRET", () -> "inbox-fixture-secret");
  }

  private static HttpServer fixtureServer(String service) throws IOException {
    var upstream = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    upstream.createContext(
        "/",
        request -> {
          try (request) {
            String path = request.getRequestURI().getPath();
            if (path.equals("/actuator/health/readiness")) {
              request.sendResponseHeaders(200, -1);
              return;
            }
            SEEN.incrementAndGet();
            var h = request.getRequestHeaders();
            var response = request.getResponseHeaders();
            response.set("X-Fixture-Service", service);
            response.set("X-Fixture-Path", request.getRequestURI().toString());
            response.set("X-Fixture-Method", request.getRequestMethod());
            response.set("X-Fixture-Bearer", String.valueOf(h.containsKey("Authorization")));
            response.set(
                "X-Fixture-Customer",
                h.getFirst("X-Customer-Id") == null ? "absent" : h.getFirst("X-Customer-Id"));
            response.set(
                "X-Fixture-Hop",
                SECRET.equals(h.getFirst("X-Commerce-Gateway"))
                    ? "verified"
                    : h.containsKey("X-Commerce-Gateway") ? "unexpected" : "absent");
            response.set("X-Fixture-Cookie", String.valueOf(h.containsKey("Cookie")));
            response.set("X-Fixture-Role", String.valueOf(h.containsKey("X-Customer-Role")));
            response.set(
                "X-Fixture-Engagement-Hop",
                "event-fixture-secret".equals(h.getFirst("X-Event-Gateway"))
                        && !h.containsKey("X-Notification-Gateway")
                    ? "event"
                    : "inbox-fixture-secret".equals(h.getFirst("X-Notification-Gateway"))
                            && !h.containsKey("X-Event-Gateway")
                        ? "inbox"
                        : "absent");
            if (path.equals("/notifications/stream")) {
              if (STALE.equals(h.getFirst("Last-Event-ID"))) {
                request.sendResponseHeaders(410, -1);
                return;
              }
              response.set("Content-Type", "text/event-stream");
              request.sendResponseHeaders(200, 0);
              request
                  .getResponseBody()
                  .write(":ready\n\n".getBytes(java.nio.charset.StandardCharsets.UTF_8));
              return;
            }
            request.sendResponseHeaders(200, -1);
          }
        });
    upstream.start();
    return upstream;
  }

  @AfterAll
  static void stop() {
    UPSTREAMS.forEach(server -> server.stop(0));
  }

  @BeforeEach
  void ready() {
    when(revocations.countExistingKeys(anyCollection())).thenReturn(Mono.just(0L));
    await()
        .atMost(Duration.ofSeconds(20))
        .untilAsserted(
            () -> assertThat(send("GET", "/events", customer(), null).statusCode()).isEqualTo(200));
  }

  private static String customer() {
    return TestTokens.seal(TestTokens.customer(CUSTOMER, Instant.now()), new byte[32]);
  }

  private HttpResponse<String> send(String method, String path, String token, String cursor)
      throws Exception {
    try (var client = HttpClient.newHttpClient()) {
      var request =
          HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api" + path))
              .timeout(Duration.ofSeconds(10))
              .header("Accept", "text/event-stream, application/json")
              .header("X-Customer-Id", UUID.randomUUID().toString())
              .header("X-Commerce-Gateway", "forged")
              .header("X-Customer-Role", "ADMIN")
              .header("X-Event-Gateway", "forged")
              .header("X-Notification-Gateway", "forged")
              .header("Cookie", "rs_refresh=fixture")
              .method(method, HttpRequest.BodyPublishers.noBody());
      if (token != null) request.header("Authorization", "Bearer " + token);
      if (cursor != null) request.header("Last-Event-ID", cursor);
      return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }
  }

  @Test
  void publicRoutesStayResponsiveDuringRedisStartupAndSessionsRecover() throws Exception {
    // Warm the public routes before simulating a stalled first connection.
    assertThat(send("GET", "/providers/search", null, null).statusCode()).isEqualTo(200);
    assertThat(send("POST", "/auth/sessions", null, null).statusCode()).isEqualTo(200);
    var started = new CountDownLatch(4);
    var release = new CountDownLatch(1);
    when(revocations.countExistingKeys(anyCollection()))
        .thenAnswer(
            call -> {
              started.countDown();
              release.await(5, TimeUnit.SECONDS);
              return Mono.error(new IllegalStateException("Redis unavailable"));
            });
    try (var client = HttpClient.newHttpClient()) {
      var request =
          HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/events"))
              .timeout(Duration.ofSeconds(10))
              .header("Authorization", "Bearer " + customer())
              .GET()
              .build();
      var pending =
          java.util.stream.IntStream.range(0, 12)
              .mapToObj(i -> client.sendAsync(request, HttpResponse.BodyHandlers.discarding()))
              .toList();
      try {
        assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(send("GET", "/providers/search", null, null).statusCode()).isEqualTo(200);
        assertThat(send("POST", "/auth/sessions", null, null).statusCode()).isEqualTo(200);
        assertThat(pending).noneMatch(response -> response.isDone());
      } finally {
        release.countDown();
      }
      for (var response : pending) {
        assertThat(response.get(5, TimeUnit.SECONDS).statusCode()).isEqualTo(503);
      }
    }
    when(revocations.countExistingKeys(anyCollection())).thenReturn(Mono.just(0L));
    assertThat(send("GET", "/events", customer(), null).statusCode()).isEqualTo(200);
    when(revocations.countExistingKeys(anyCollection())).thenReturn(Mono.just(1L));
    assertThat(send("GET", "/events", customer(), null).statusCode()).isEqualTo(401);
  }

  @Test
  void forwardsOnlyContractOperations() throws Exception {
    for (var operation :
        List.of(
            "GET /events",
            "GET /events?limit=5",
            "GET /events/favorites",
            "GET /events/" + EVENT,
            "PUT /events/" + EVENT + "/favorite",
            "DELETE /events/" + EVENT + "/favorite",
            "GET /notifications",
            "GET /notifications?limit=10",
            "GET /notifications/stream")) {
      var parts = operation.split(" ", 2);
      var result = send(parts[0], parts[1], customer(), null);
      assertThat(result.statusCode()).as(operation).isEqualTo(200);
      assertThat(result.headers().firstValue("X-Fixture-Service"))
          .contains(parts[1].startsWith("/events") ? "event-service" : "notification-service");
      assertThat(result.headers().firstValue("Cache-Control")).contains("no-store");
      assertThat(result.headers().firstValue("X-Fixture-Path")).contains(parts[1]);
      assertThat(result.headers().firstValue("X-Fixture-Method")).contains(parts[0]);
      assertThat(result.headers().firstValue("X-Fixture-Bearer")).contains("false");
      assertThat(result.headers().firstValue("X-Fixture-Customer")).contains(CUSTOMER.toString());
      assertThat(result.headers().firstValue("X-Fixture-Hop")).contains("absent");
      assertThat(result.headers().firstValue("X-Fixture-Cookie")).contains("false");
      assertThat(result.headers().firstValue("X-Fixture-Role")).contains("true");
      assertThat(result.headers().firstValue("X-Fixture-Engagement-Hop"))
          .contains(parts[1].startsWith("/events") ? "event" : "inbox");
    }
    int prior = SEEN.get();
    for (var operation :
        List.of(
            "POST /events/" + EVENT,
            "PATCH /events",
            "DELETE /events/favorites",
            "POST /events/" + EVENT + "/favorite",
            "PUT /events/favorites",
            "PUT /events/favorites/favorite",
            "GET /events/" + EVENT + "/favorite",
            "GET /events/internal",
            "POST /notifications",
            "GET /notifications/internal",
            "POST /memberships/me",
            "GET /memberships/internal")) {
      var parts = operation.split(" ", 2);
      assertThat(send(parts[0], parts[1], customer(), null).statusCode())
          .as(operation)
          .isEqualTo(404);
    }
    assertThat(SEEN.get()).isEqualTo(prior);
  }

  @Test
  void onlyVerifiedAdminsCanWriteRegionalEvents() throws Exception {
    var claims = TestTokens.customer(CUSTOMER, Instant.now());
    claims.put("role", "ADMIN");
    String admin = TestTokens.seal(claims, new byte[32]);
    for (String method : List.of("POST", "PATCH", "DELETE")) {
      String path = method.equals("POST") ? "/events" : "/events/" + EVENT;
      int prior = SEEN.get();
      assertThat(send(method, path, null, null).statusCode()).isEqualTo(401);
      assertThat(send(method, path, customer(), null).statusCode()).isEqualTo(403);
      assertThat(SEEN.get()).isEqualTo(prior);
      var response = send(method, path, admin, null);
      assertThat(response.statusCode()).isEqualTo(200);
      assertThat(response.headers().firstValue("X-Fixture-Method")).contains(method);
      assertThat(response.headers().firstValue("X-Fixture-Path")).contains(path);
      assertThat(response.headers().firstValue("X-Fixture-Engagement-Hop")).contains("event");
      assertThat(response.headers().firstValue("X-Fixture-Bearer")).contains("false");
      assertThat(response.headers().firstValue("X-Fixture-Cookie")).contains("false");
      assertThat(SEEN.get()).isEqualTo(prior + 1);
    }
    when(revocations.countExistingKeys(anyCollection())).thenReturn(Mono.just(1L));
    assertThat(send("DELETE", "/events/" + EVENT, admin, null).statusCode()).isEqualTo(401);
  }

  @Test
  void membershipUsesPrivateCommerceIdentity() throws Exception {
    var result = send("GET", "/memberships/me", customer(), null);
    assertThat(result.statusCode()).isEqualTo(200);
    assertThat(result.headers().firstValue("X-Fixture-Path")).contains("/memberships/me");
    assertThat(result.headers().firstValue("X-Fixture-Service")).contains("commerce-service");
    assertThat(result.headers().firstValue("Cache-Control")).contains("no-store");
    assertThat(result.headers().firstValue("X-Fixture-Customer")).contains(CUSTOMER.toString());
    assertThat(result.headers().firstValue("X-Fixture-Hop")).contains("verified");
    assertThat(result.headers().firstValue("X-Fixture-Bearer")).contains("false");
  }

  @Test
  void rejectsAnonymousRevokedAndWrongRoleBeforeUpstream() throws Exception {
    int prior = SEEN.get();
    for (var path :
        List.of(
            "/events",
            "/events/favorites",
            "/events/" + EVENT,
            "/notifications",
            "/notifications/stream",
            "/memberships/me")) {
      assertThat(send("GET", path, null, STALE).statusCode()).as(path).isEqualTo(401);
    }
    assertThat(send("PUT", "/events/" + EVENT + "/favorite", null, null).statusCode())
        .isEqualTo(401);
    assertThat(send("DELETE", "/events/" + EVENT + "/favorite", null, null).statusCode())
        .isEqualTo(401);
    when(revocations.countExistingKeys(anyCollection())).thenReturn(Mono.just(1L));
    assertThat(send("GET", "/notifications/stream", customer(), STALE).statusCode()).isEqualTo(401);
    when(revocations.countExistingKeys(anyCollection())).thenReturn(Mono.empty());
    assertThat(send("GET", "/events", customer(), null).statusCode()).isEqualTo(503);
    when(revocations.countExistingKeys(anyCollection())).thenReturn(Mono.just(0L));
    var admin = TestTokens.customer(CUSTOMER, Instant.now());
    admin.put("role", "ADMIN");
    var token = TestTokens.seal(admin, new byte[32]);
    assertThat(send("PUT", "/events/" + EVENT + "/favorite", token, null).statusCode())
        .isEqualTo(403);
    assertThat(SEEN.get()).isEqualTo(prior);
    assertThat(send("GET", "/events", token, null).statusCode()).isEqualTo(200);
  }

  @Test
  void forwardsStaleCursorAndAllowsFreshConnection() throws Exception {
    var response = send("GET", "/notifications/stream", customer(), STALE);
    assertThat(response.statusCode()).isEqualTo(410);
    assertThat(response.headers().firstValue("Cache-Control")).contains("no-store");
    assertThat(response.body()).isEmpty();
    var fresh = send("GET", "/notifications/stream", customer(), null);
    assertThat(fresh.statusCode()).isEqualTo(200);
    assertThat(fresh.body()).isEqualTo(":ready\n\n");
  }
}
