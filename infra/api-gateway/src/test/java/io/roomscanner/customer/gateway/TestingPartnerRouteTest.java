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
@ActiveProfiles({"commerce", "testing-partner"})
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "spring.cloud.discovery.enabled=true",
      "eureka.client.enabled=false",
      "roomscanner.gateway.access-key=" + TestingPartnerRouteTest.ACCESS_KEY
    })
class TestingPartnerRouteTest {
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
  void onlyTheVerifiedCustomerCanUseTheListedPmsRoutes() throws Exception {
    String token = TestTokens.seal(TestTokens.customer(CUSTOMER, Instant.now()), new byte[32]);
    await()
        .atMost(Duration.ofSeconds(20))
        .untilAsserted(
            () ->
                assertThat(send("GET", "../demo/partner/link", token).statusCode()).isEqualTo(200));
    for (var path :
        List.of(
            "../demo/partner",
            "../demo/partner/link",
            "../demo/partner/019af234-5100-7000-8d00-000000000001")) {
      var response = send("GET", path, token);
      assertThat(response.statusCode()).isEqualTo(200);
      assertThat(response.headers().firstValue("X-Gateway-Check")).contains("ok");
      assertThat(response.headers().firstValue("X-Seen-Customer")).contains(CUSTOMER.toString());
      assertThat(response.headers().firstValue("X-Seen-Authorization")).contains("false");
    }
    for (var action : List.of("quote", "payment", "payment-return", "cancellation")) {
      var response =
          send("POST", "../demo/partner/019af234-5100-7000-8d00-000000000001/" + action, token);
      assertThat(response.statusCode()).isEqualTo(200);
    }
    var oversized =
        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/demo/partner"))
            .header("Authorization", "Bearer " + token)
            .POST(HttpRequest.BodyPublishers.ofString("x".repeat(65537)))
            .build();
    assertThat(client.send(oversized, HttpResponse.BodyHandlers.discarding()).statusCode())
        .isEqualTo(413);
    var chunked =
        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/demo/partner"))
            .version(java.net.http.HttpClient.Version.HTTP_1_1)
            .header("Authorization", "Bearer " + token)
            .POST(
                HttpRequest.BodyPublishers.ofInputStream(
                    () -> new java.io.ByteArrayInputStream(new byte[65537])))
            .build();
    assertThat(client.send(chunked, HttpResponse.BodyHandlers.discarding()).statusCode())
        .isEqualTo(411);
    assertThat(send("POST", "../demo/partner/link", token).statusCode()).isEqualTo(404);
    assertThat(send("GET", "../demo/partner/not-a-uuid", token).statusCode()).isEqualTo(404);
    assertThat(
            send("POST", "../demo/partner/019af234-5100-7000-8d00-000000000001/unknown", token)
                .statusCode())
        .isEqualTo(404);
    assertThat(send("GET", "../demo/partner/link", null).statusCode()).isEqualTo(401);
    when(revocations.countExistingKeys(anyCollection())).thenReturn(Mono.just(1L));
    assertThat(send("GET", "../demo/partner/link", token).statusCode()).isEqualTo(401);
  }
}
