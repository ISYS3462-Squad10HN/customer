package io.roomscanner.customer.gateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

@ActiveProfiles("commerce-demo")
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {"spring.cloud.discovery.enabled=true", "eureka.client.enabled=false"})
class CommercePaymentRouteTest {
  @LocalServerPort int port;
  private static HttpServer commerce;
  private final HttpClient client = HttpClient.newHttpClient();

  @DynamicPropertySource
  static void fixture(DynamicPropertyRegistry properties) throws IOException {
    commerce = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    commerce.createContext(
        "/",
        exchange -> {
          try (exchange) {
            exchange
                .getResponseHeaders()
                .set("X-Forwarded-Path", exchange.getRequestURI().getPath());
            exchange.sendResponseHeaders(
                exchange.getRequestHeaders().containsKey("X-Customer-Id") ? 400 : 200, -1);
          }
        });
    commerce.start();
    properties.add(
        "spring.cloud.discovery.client.simple.instances.commerce-service[0].uri",
        () -> "http://127.0.0.1:" + commerce.getAddress().getPort());
  }

  @AfterAll
  static void stop() {
    commerce.stop(0);
  }

  private HttpResponse<Void> send(String method, String path) throws Exception {
    return client.send(
        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/payments/" + path))
            .timeout(Duration.ofSeconds(6))
            .header("X-Customer-Id", "untrusted")
            .method(method, HttpRequest.BodyPublishers.noBody())
            .build(),
        HttpResponse.BodyHandlers.discarding());
  }

  @Test
  void allowsOnlyKnownCardRoutesAndStripsUntrustedIdentity() throws Exception {
    await()
        .atMost(Duration.ofSeconds(20))
        .untilAsserted(() -> assertThat(send("GET", "config").statusCode()).isEqualTo(200));
    for (var path : new String[] {"attempt/card", "attempt/next-action", "attempt/verify"}) {
      var response = send(path.endsWith("next-action") ? "GET" : "POST", path);
      assertThat(response.statusCode()).isEqualTo(200);
      assertThat(response.headers().firstValue("X-Forwarded-Path")).contains("/payments/" + path);
    }
    assertThat(send("POST", "attempt/unknown").statusCode()).isEqualTo(404);
    assertThat(send("DELETE", "attempt/card").statusCode()).isEqualTo(404);
  }
}
