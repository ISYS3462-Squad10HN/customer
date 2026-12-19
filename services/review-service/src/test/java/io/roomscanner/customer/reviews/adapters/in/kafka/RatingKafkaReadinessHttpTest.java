package io.roomscanner.customer.reviews.adapters.in.kafka;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties =
        "spring.autoconfigure.exclude=org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration")
class RatingKafkaReadinessHttpTest {
  @LocalServerPort private int port;

  @MockitoSpyBean(name = "ratingKafka")
  private RatingKafkaHealthIndicator ratings;

  private final HttpClient client =
      HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

  @Test
  void readinessReturns503ForUnavailableRatingsWhileLivenessRemainsHealthy() throws Exception {
    doReturn(Health.down().build()).when(ratings).health();
    var unavailable = get("readiness");
    assertEquals(503, unavailable.statusCode());
    assertTrue(unavailable.body().contains("\"status\":\"DOWN\""));
    assertFalse(unavailable.body().contains("components"));
    assertEquals(200, get("liveness").statusCode());
    doReturn(Health.up().build()).when(ratings).health();
    assertEquals(200, get("readiness").statusCode());
  }

  private HttpResponse<String> get(String probe) throws Exception {
    return client.send(
        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/actuator/health/" + probe))
            .timeout(Duration.ofSeconds(5))
            .GET()
            .build(),
        HttpResponse.BodyHandlers.ofString());
  }
}
