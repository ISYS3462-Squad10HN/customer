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
import java.time.Duration;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.cloud.loadbalancer.core.HealthCheckServiceInstanceListSupplier;
import org.springframework.cloud.loadbalancer.core.ServiceInstanceListSupplier;
import org.springframework.cloud.loadbalancer.support.LoadBalancerClientFactory;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "spring.cloud.discovery.enabled=true",
      "eureka.client.enabled=false",
      "spring.cloud.gateway.server.webflux.routes[0].id=readiness-test",
      "spring.cloud.gateway.server.webflux.routes[0].uri=lb://readiness-fixture",
      "spring.cloud.gateway.server.webflux.routes[0].predicates[0]=Path=/probe",
      "spring.cloud.gateway.server.webflux.routes[0].filters[0]=SetPath=/actuator/health/readiness"
    })
class GatewayDiscoveryReadinessTest {
  private static final HttpServer UNHEALTHY = replica(503, "unhealthy");
  private static final HttpServer HEALTHY = replica(200, "healthy");

  @LocalServerPort private int port;
  @Autowired private LoadBalancerClientFactory loadBalancers;

  @DynamicPropertySource
  static void configureDiscovery(DynamicPropertyRegistry registry) {
    String instances = "spring.cloud.discovery.client.simple.instances.readiness-fixture";
    registry.add(instances + "[0].uri", () -> uri(UNHEALTHY));
    registry.add(instances + "[1].uri", () -> uri(HEALTHY));
  }

  @AfterAll
  static void stopReplicas() {
    UNHEALTHY.stop(0);
    HEALTHY.stop(0);
  }

  @Test
  void searchWithoutAReadyInstanceReturnsControlledUnavailable() throws Exception {
    var request =
        HttpRequest.newBuilder(
                URI.create("http://127.0.0.1:" + port + "/api/providers/search?city=Tokyo"))
            .timeout(Duration.ofSeconds(12))
            .build();
    var response = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
    assertThat(response.statusCode()).isEqualTo(503);
    assertThat(response.body())
        .contains("SEARCH_UNAVAILABLE", "traceId")
        .doesNotContain("discovery-service", "localhost");
    assertThat(response.headers().firstValue("Cache-Control")).contains("no-store");
  }

  @Test
  void routesOnlyToTheReadyDiscoveredReplica() {
    assertThat(loadBalancers.getInstance("readiness-fixture", ServiceInstanceListSupplier.class))
        .isInstanceOf(HealthCheckServiceInstanceListSupplier.class);

    var client = HttpClient.newHttpClient();
    var request =
        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/probe"))
            .timeout(Duration.ofSeconds(3))
            .build();
    await()
        .atMost(Duration.ofSeconds(12))
        .untilAsserted(
            () -> {
              for (int attempt = 0; attempt < 4; attempt++) {
                var response = client.send(request, HttpResponse.BodyHandlers.ofString());
                assertThat(response.statusCode()).isEqualTo(200);
                assertThat(response.body()).isEqualTo("healthy");
              }
            });
  }

  private static String uri(HttpServer replica) {
    return "http://127.0.0.1:" + replica.getAddress().getPort();
  }

  private static HttpServer replica(int status, String body) {
    try {
      var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
      server.createContext(
          "/actuator/health/readiness",
          exchange -> {
            byte[] response = body.getBytes(java.nio.charset.StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, response.length);
            try (var output = exchange.getResponseBody()) {
              output.write(response);
            }
          });
      server.start();
      return server;
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
