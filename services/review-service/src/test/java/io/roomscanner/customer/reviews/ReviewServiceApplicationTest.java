package io.roomscanner.customer.reviews;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    useMainMethod = SpringBootTest.UseMainMethod.ALWAYS,
    properties =
        "spring.autoconfigure.exclude=org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration")
class ReviewServiceApplicationTest {
  @LocalServerPort private int port;

  private final HttpClient client =
      HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

  @Test
  void exposesReadinessWithoutDiagnosticDetails() throws Exception {
    var response = get("/actuator/health/readiness");

    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(response.body()).contains("\"status\":\"UP\"");
    assertThat(response.body()).doesNotContain("\"components\"");
  }

  @Test
  void keepsUnimplementedApplicationRoutesClosed() throws Exception {
    var response = get("/api/v1/scaffold-unimplemented");

    assertThat(response.statusCode()).isEqualTo(404);
  }

  @Test
  void servesThePublicFeedbackOptionsInThePinnedShape() throws Exception {
    var response = get("/reviews/feedback-options");
    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(response.headers().firstValue("Content-Type").orElseThrow())
        .startsWith("application/json");
    var catalogue = new JsonMapper().readTree(response.body());
    assertThat(catalogue.propertyNames())
        .containsExactlyInAnyOrder("SERVICE", "FRIENDLINESS", "ROOM");
    for (var category : catalogue) {
      assertThat(category.propertyNames())
          .containsExactlyInAnyOrder("1_2_STARS", "3_STARS", "4_5_STARS");
      for (var band : category) {
        assertThat(band.isArray()).isTrue();
        assertThat(band.size()).isEqualTo(2);
        for (var option : band) {
          assertThat(option.propertyNames()).containsExactlyInAnyOrder("optionCode", "label");
          assertThat(option.path("optionCode").asString()).isNotBlank();
          assertThat(option.path("label").asString()).isNotBlank();
        }
      }
    }
    var first = catalogue.path("SERVICE").path("4_5_STARS").get(0);
    assertThat(first.path("optionCode").asString()).isEqualTo("SERVICE_FOOD_DELICIOUS");
    assertThat(first.path("label").asString()).isEqualTo("The food is delicious");
  }

  private HttpResponse<String> get(String path) throws Exception {
    var request =
        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
            .timeout(Duration.ofSeconds(5))
            .GET()
            .build();

    return client.send(request, HttpResponse.BodyHandlers.ofString());
  }
}
