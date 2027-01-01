package io.roomscanner.customer.gateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.when;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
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

/** The browser cannot supply any part of the private Event or Inbox identity. */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "spring.cloud.discovery.enabled=true",
      "eureka.client.enabled=false",
      "roomscanner.gateway.access-key=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="
    })
class EngagementPrivateRouteTest {
  private static final String EVENT = UUID.randomUUID().toString();
  private static final String INBOX = UUID.randomUUID().toString();
  private static final UUID CUSTOMER = UUID.randomUUID();
  private static final UUID EVENT_ID = UUID.randomUUID();
  private static HttpServer backend;
  @LocalServerPort int port;
  @MockitoBean ReactiveStringRedisTemplate revocations;
  private final HttpClient http = HttpClient.newHttpClient();

  @DynamicPropertySource
  static void configure(DynamicPropertyRegistry properties) throws Exception {
    backend = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    backend.createContext(
        "/",
        exchange -> {
          try (exchange) {
            var headers = exchange.getRequestHeaders();
            var result = exchange.getResponseHeaders();
            result.set(
                "X-Customer",
                headers.getFirst("X-Customer-Id") == null ? "" : headers.getFirst("X-Customer-Id"));
            result.set(
                "X-Role",
                headers.getFirst("X-Customer-Role") == null
                    ? ""
                    : headers.getFirst("X-Customer-Role"));
            result.set(
                "X-Session",
                headers.getFirst("X-Session-Id") == null ? "" : headers.getFirst("X-Session-Id"));
            result.set(
                "X-Token",
                headers.getFirst("X-Token-Id") == null ? "" : headers.getFirst("X-Token-Id"));
            result.set(
                "X-Expiry",
                headers.getFirst("X-Session-Expires-At") == null
                    ? ""
                    : headers.getFirst("X-Session-Expires-At"));
            result.set(
                "X-Event-OK",
                String.valueOf(List.of(EVENT).equals(headers.get("X-Event-Gateway"))));
            result.set(
                "X-Inbox-OK",
                String.valueOf(List.of(INBOX).equals(headers.get("X-Notification-Gateway"))));
            result.set("X-Has-Event", String.valueOf(headers.containsKey("X-Event-Gateway")));
            result.set(
                "X-Has-Inbox", String.valueOf(headers.containsKey("X-Notification-Gateway")));
            result.set("X-Has-Bearer", String.valueOf(headers.containsKey("Authorization")));
            result.set("X-Has-Cookie", String.valueOf(headers.containsKey("Cookie")));
            exchange.sendResponseHeaders(200, -1);
          }
        });
    backend.start();
    properties.add("GATEWAY_EVENT_SECRET", () -> EVENT);
    properties.add("GATEWAY_NOTIFICATION_SECRET", () -> INBOX);
    for (String service : List.of("event-service", "notification-service"))
      properties.add(
          "spring.cloud.discovery.client.simple.instances." + service + "[0].uri",
          () -> "http://127.0.0.1:" + backend.getAddress().getPort());
  }

  @AfterAll
  static void stop() {
    backend.stop(0);
  }

  @BeforeEach
  void active() {
    when(revocations.countExistingKeys(anyCollection())).thenReturn(Mono.just(0L));
  }

  private HttpResponse<Void> send(String path, String token) throws Exception {
    var request =
        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
            .timeout(Duration.ofSeconds(6))
            .header("X-Customer-Id", UUID.randomUUID().toString())
            .header("X-Customer-Role", "ADMIN")
            .header("X-Session-Id", UUID.randomUUID().toString())
            .header("X-Token-Id", UUID.randomUUID().toString())
            .header("X-Session-Expires-At", "9999999999")
            .header("X-Event-Gateway", "forged")
            .header("X-Notification-Gateway", "forged")
            .header("Cookie", "refresh=forged")
            .GET();
    if (token != null) request.header("Authorization", "Bearer " + token);
    return http.send(request.build(), HttpResponse.BodyHandlers.discarding());
  }

  @Test
  void privateHopsReplaceEveryBrowserClaimAndNeverForwardCredentials() throws Exception {
    Map<String, Object> claims = TestTokens.customer(CUSTOMER, Instant.now());
    String token = TestTokens.seal(claims, new byte[32]);
    await()
        .atMost(Duration.ofSeconds(20))
        .untilAsserted(
            () -> assertThat(send("/api/events/" + EVENT_ID, token).statusCode()).isEqualTo(200));
    for (String path :
        List.of(
            "/api/events",
            "/api/events/favorites",
            "/api/notifications",
            "/api/notifications/stream")) {
      var response = send(path, token);
      assertThat(response.statusCode()).as(path).isEqualTo(200);
      assertThat(response.headers().firstValue("X-Customer")).contains(CUSTOMER.toString());
      assertThat(response.headers().firstValue("X-Role")).contains("CUSTOMER");
      assertThat(response.headers().firstValue("X-Session")).contains(claims.get("sid").toString());
      assertThat(response.headers().firstValue("X-Token")).contains(claims.get("jti").toString());
      assertThat(response.headers().firstValue("X-Expiry")).contains(claims.get("exp").toString());
      assertThat(response.headers().firstValue("X-Has-Bearer")).contains("false");
      assertThat(response.headers().firstValue("X-Has-Cookie")).contains("false");
      boolean event = path.contains("/events");
      assertThat(response.headers().firstValue("X-Event-OK")).contains(String.valueOf(event));
      assertThat(response.headers().firstValue("X-Inbox-OK")).contains(String.valueOf(!event));
      assertThat(response.headers().firstValue("X-Has-Event")).contains(String.valueOf(event));
      assertThat(response.headers().firstValue("X-Has-Inbox")).contains(String.valueOf(!event));
    }
  }

  @Test
  void anonymousRevokedAndAdminWriteSessionsAreRefused() throws Exception {
    assertThat(send("/api/events", null).statusCode()).isEqualTo(401);
    var claims = TestTokens.customer(CUSTOMER, Instant.now());
    claims.put("role", "ADMIN");
    String admin = TestTokens.seal(claims, new byte[32]);
    await()
        .atMost(Duration.ofSeconds(20))
        .untilAsserted(() -> assertThat(send("/api/events", admin).statusCode()).isEqualTo(200));
    assertThat(send("/api/events/favorites", admin).statusCode()).isEqualTo(403);
    when(revocations.countExistingKeys(anyCollection())).thenReturn(Mono.just(1L));
    assertThat(send("/api/events", admin).statusCode()).isEqualTo(401);
  }
}
