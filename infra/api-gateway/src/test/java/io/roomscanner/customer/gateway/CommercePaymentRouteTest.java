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
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import reactor.core.publisher.Mono;

/** Card routes reach Commerce only with a verified session, and only as that customer. */
@ActiveProfiles("commerce-demo")
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "spring.cloud.discovery.enabled=true",
      "eureka.client.enabled=false",
      "roomscanner.gateway.access-key=" + CommercePaymentRouteTest.ACCESS_KEY
    })
class CommercePaymentRouteTest {
  static final String ACCESS_KEY = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=";
  private static final String GATEWAY_KEY = UUID.randomUUID().toString();
  static final UUID CUSTOMER = UUID.fromString("019af234-5100-7000-8d00-00000000000a");
  private static HttpServer commerce;

  @LocalServerPort int port;
  @MockitoBean ReactiveStringRedisTemplate revocations;
  private final HttpClient client = HttpClient.newHttpClient();

  @DynamicPropertySource
  static void fixture(DynamicPropertyRegistry properties) throws IOException {
    commerce = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    commerce.createContext(
        "/",
        exchange -> {
          try (exchange) {
            var forwarded = exchange.getResponseHeaders();
            forwarded.set("X-Forwarded-Path", exchange.getRequestURI().getPath());
            var credentials = exchange.getRequestHeaders().get("X-Commerce-Gateway");
            forwarded.set(
                "X-Gateway-Check",
                credentials == null
                    ? "absent"
                    : credentials.equals(List.of(GATEWAY_KEY)) ? "ok" : "bad");
            forwarded.set(
                "X-Seen-Customer",
                String.join(
                    ",", exchange.getRequestHeaders().getOrDefault("X-Customer-Id", List.of())));
            forwarded.set(
                "X-Seen-Authorization",
                String.valueOf(exchange.getRequestHeaders().containsKey("Authorization")));
            forwarded.set(
                "X-Seen-Attempt",
                String.join(
                    ",", exchange.getRequestHeaders().getOrDefault("Idempotency-Key", List.of())));
            exchange.sendResponseHeaders(200, -1);
          }
        });
    commerce.start();
    properties.add("GATEWAY_COMMERCE_SECRET", () -> GATEWAY_KEY);
    properties.add(
        "spring.cloud.discovery.client.simple.instances.commerce-service[0].uri",
        () -> "http://127.0.0.1:" + commerce.getAddress().getPort());
  }

  @AfterAll
  static void stop() {
    commerce.stop(0);
  }

  @BeforeEach
  void noSessionIsRevoked() {
    when(revocations.countExistingKeys(anyCollection())).thenReturn(Mono.just(0L));
  }

  HttpResponse<Void> send(String method, String path, String token) throws Exception {
    var request =
        HttpRequest.newBuilder(
                URI.create("http://127.0.0.1:" + port + "/api/payments/").resolve(path))
            .timeout(Duration.ofSeconds(6))
            .header("X-Customer-Id", "019af234-5100-7000-8d00-00000000000b")
            .header("X-Commerce-Gateway", "forged")
            .method(method, HttpRequest.BodyPublishers.noBody());
    if (token != null) request.header("Authorization", "Bearer " + token);
    return client.send(request.build(), HttpResponse.BodyHandlers.discarding());
  }

  @Test
  void missingEngagementInstancesDoNotLookLikeEmptyResults() throws Exception {
    var token = TestTokens.seal(TestTokens.customer(CUSTOMER, Instant.now()), new byte[32]);
    for (String path : List.of("../events", "../notifications/stream")) {
      var result = send("GET", path, token);
      assertThat(result.statusCode()).as(path).isEqualTo(503);
      assertThat(result.headers().firstValue("Cache-Control")).contains("no-store");
      assertThat(result.headers().firstValue("Content-Type")).contains("application/json");
    }
  }

  @Test
  void membershipUsesTheVerifiedCommerceBoundary() throws Exception {
    var token = TestTokens.seal(TestTokens.customer(CUSTOMER, Instant.now()), new byte[32]);
    var result = send("GET", "../memberships/me", token);
    assertThat(result.statusCode()).isEqualTo(200);
    assertThat(result.headers().firstValue("X-Forwarded-Path")).contains("/memberships/me");
    assertThat(result.headers().firstValue("X-Gateway-Check")).contains("ok");
    assertThat(result.headers().firstValue("X-Seen-Customer")).contains(CUSTOMER.toString());
    assertThat(result.headers().firstValue("X-Seen-Authorization")).contains("false");
  }

  @Test
  void allowsOnlyKnownCardRoutesAsTheVerifiedCustomer() throws Exception {
    String token = TestTokens.seal(TestTokens.customer(CUSTOMER, Instant.now()), new byte[32]);
    await()
        .atMost(Duration.ofSeconds(20))
        .untilAsserted(() -> assertThat(send("GET", "config", token).statusCode()).isEqualTo(200));
    for (var path : new String[] {"attempt/card", "attempt/next-action", "attempt/verify"}) {
      var response = send(path.endsWith("next-action") ? "GET" : "POST", path, token);
      assertThat(response.statusCode()).isEqualTo(200);
      assertThat(response.headers().firstValue("X-Forwarded-Path")).contains("/payments/" + path);
      // The forged header is replaced by the token's subject; the token itself stays at the edge.
      assertThat(response.headers().firstValue("X-Seen-Customer")).contains(CUSTOMER.toString());
      assertThat(response.headers().firstValue("X-Gateway-Check")).contains("ok");
      assertThat(response.headers().firstValue("X-Seen-Authorization")).contains("false");
    }
    assertThat(send("POST", "attempt/unknown", token).statusCode()).isEqualTo(404);
    assertThat(send("DELETE", "attempt/card", token).statusCode()).isEqualTo(404);
  }

  @Test
  void stripeWebhookReachesCommerceWithoutInternalHeadersOrASession() {
    var request =
        HttpRequest.newBuilder(
                URI.create("http://127.0.0.1:" + port + "/api/webhooks/payments/stripe"))
            .timeout(Duration.ofSeconds(6))
            .header("X-Customer-Id", CUSTOMER.toString())
            .header("X-Commerce-Gateway", "forged")
            .POST(HttpRequest.BodyPublishers.ofString("{}"))
            .build();
    await()
        .atMost(Duration.ofSeconds(20))
        .untilAsserted(
            () -> {
              var response = client.send(request, HttpResponse.BodyHandlers.discarding());
              assertThat(response.statusCode()).isEqualTo(200);
              assertThat(response.headers().firstValue("X-Forwarded-Path"))
                  .contains("/webhooks/payments/stripe");
              assertThat(response.headers().firstValue("X-Seen-Customer")).contains("");
              assertThat(response.headers().firstValue("X-Gateway-Check")).contains("absent");
            });
  }

  @Test
  void premiumCheckoutRetryRequiresTheVerifiedCustomerAndPreservesTheKey() throws Exception {
    String token = TestTokens.seal(TestTokens.customer(CUSTOMER, Instant.now()), new byte[32]);
    String attempt = UUID.randomUUID().toString();
    var builder =
        HttpRequest.newBuilder(
                URI.create("http://127.0.0.1:" + port + "/api/memberships/premium/checkout"))
            .timeout(Duration.ofSeconds(6))
            .header("Authorization", "Bearer " + token)
            .header("Idempotency-Key", attempt)
            .header("X-Customer-Id", UUID.randomUUID().toString())
            .header("X-Commerce-Gateway", "forged")
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString("{\"returnPath\":\"/account/premium\"}"));
    var response = client.send(builder.build(), HttpResponse.BodyHandlers.discarding());
    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(response.headers().firstValue("X-Forwarded-Path"))
        .contains("/memberships/premium/checkout");
    assertThat(response.headers().firstValue("X-Seen-Customer")).contains(CUSTOMER.toString());
    assertThat(response.headers().firstValue("X-Gateway-Check")).contains("ok");
    assertThat(response.headers().firstValue("X-Seen-Attempt")).contains(attempt);
    when(revocations.countExistingKeys(anyCollection())).thenReturn(Mono.just(1L));
    assertThat(client.send(builder.build(), HttpResponse.BodyHandlers.discarding()).statusCode())
        .isEqualTo(401);
  }

  @Test
  void cardRoutesRefuseARequestWithoutASession() throws Exception {
    assertThat(send("POST", "attempt/card", null).statusCode()).isEqualTo(401);
  }
}
