package io.roomscanner.customer.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.cloud.gateway.route.RouteLocator;
import org.springframework.cloud.gateway.route.builder.RouteLocatorBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.http.HttpMethod;

/** Transport check only. The test route and synthetic upstream do not authenticate a user. */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {"eureka.client.enabled=false", "spring.cloud.discovery.enabled=false"})
class NotificationCursorRouteTest {
  @TestConfiguration
  static class Fixture {
    @Bean(destroyMethod = "close")
    Upstream upstream() throws IOException {
      return new Upstream();
    }

    @Bean
    RouteLocator testStream(RouteLocatorBuilder routes, Upstream upstream) {
      return routes
          .routes()
          .route(
              "fixture-inbox-stream",
              r ->
                  r.path("/api/notifications/stream")
                      .and()
                      .method(HttpMethod.GET)
                      .filters(f -> f.stripPrefix(1))
                      .uri("http://127.0.0.1:" + upstream.server.getAddress().getPort()))
          .build();
    }
  }

  static class Upstream implements AutoCloseable {
    final HttpServer server;
    final String stale = UUID.randomUUID().toString();

    Upstream() throws IOException {
      server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
      server.createContext(
          "/notifications/stream",
          exchange -> {
            try (exchange) {
              var cursor = exchange.getRequestHeaders().getFirst("Last-Event-ID");
              exchange.getResponseHeaders().set("Cache-Control", "no-store");
              exchange.sendResponseHeaders(
                  cursor == null ? 200 : stale.equals(cursor) ? 410 : 400, -1);
            }
          });
      server.start();
    }

    public void close() {
      server.stop(0);
    }
  }

  @Test
  void forwardsStaleCursorAndAllowsFreshConnection(
      @LocalServerPort int port,
      @org.springframework.beans.factory.annotation.Autowired Upstream upstream)
      throws Exception {
    var uri = URI.create("http://127.0.0.1:" + port + "/api/notifications/stream");
    try (var client = HttpClient.newHttpClient()) {
      var request =
          HttpRequest.newBuilder(uri)
              .timeout(Duration.ofSeconds(10))
              .header("Accept", "text/event-stream");
      var fresh = request.build();
      var stale = request.header("Last-Event-ID", upstream.stale).build();
      var response = client.send(stale, HttpResponse.BodyHandlers.ofString());
      assertThat(response.statusCode()).isEqualTo(410);
      assertThat(response.headers().firstValue("Cache-Control")).contains("no-store");
      assertThat(response.body()).isEmpty();
      assertThat(client.send(fresh, HttpResponse.BodyHandlers.ofString()).statusCode())
          .isEqualTo(200);
    }
  }
}
