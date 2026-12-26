package io.roomscanner.customer.gateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.sun.net.httpserver.HttpServer;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.json.JsonMapper;

/** Identity stops while the gateway still believes it is ready, and stays away (BE-U07). */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "spring.cloud.discovery.enabled=true",
      "eureka.client.enabled=false",
      "spring.cloud.loadbalancer.health-check.refetch-instances-interval=1s",
      "roomscanner.gateway.auth.requests-per-minute=1000"
    })
class IdentityOutageTest {
  private static final ExecutorService EXECUTOR = Executors.newVirtualThreadPerTaskExecutor();
  private static final HttpServer IDENTITY =
      IdentityRoutesTest.start(
          exchange -> {
            exchange.sendResponseHeaders(401, -1);
            exchange.close();
          },
          EXECUTOR);

  @LocalServerPort private int port;
  private final HttpClient client = HttpClient.newHttpClient();

  @DynamicPropertySource
  static void discovery(DynamicPropertyRegistry properties) {
    properties.add(
        "spring.cloud.discovery.client.simple.instances.identity-service[0].uri",
        () -> "http://127.0.0.1:" + IDENTITY.getAddress().getPort());
  }

  @AfterAll
  static void stop() {
    EXECUTOR.shutdownNow();
  }

  @Test
  void aStoppedIdentityIsReportedAtOnceWithTheContractError() throws Exception {
    await()
        .atMost(Duration.ofSeconds(25))
        .untilAsserted(() -> assertThat(signIn().statusCode()).isEqualTo(401));

    IDENTITY.stop(0);

    // The first request may go out on the kept connection just as it closes. Identity may have
    // received it, so 504 is the honest answer to that one. Every later request finds the
    // connection refused, then the readiness check takes the instance out: always 503.
    boolean first = true;
    long end = System.nanoTime() + Duration.ofSeconds(3).toNanos();
    while (System.nanoTime() < end) {
      long start = System.nanoTime();
      var response = signIn();
      assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(3));
      boolean lostOnTheWay = first && response.statusCode() == 504;
      first = false;
      assertThat(response.statusCode()).isEqualTo(lostOnTheWay ? 504 : 503);
      assertThat(response.headers().firstValue("Cache-Control")).contains("no-store");
      var body = new JsonMapper().readTree(response.body());
      assertThat(body.path("code").asString())
          .isEqualTo(lostOnTheWay ? "GATEWAY_TIMEOUT" : "SERVICE_UNAVAILABLE");
      assertThat(body.path("traceId").asString()).matches("[0-9a-f-]{36}");
      Thread.sleep(100);
    }
  }

  private HttpResponse<String> signIn() throws Exception {
    return client.send(
        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/auth/sessions"))
            .timeout(Duration.ofSeconds(6))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString("{}"))
            .build(),
        HttpResponse.BodyHandlers.ofString());
  }
}
