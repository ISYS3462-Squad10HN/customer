package io.roomscanner.customer.reviews;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;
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
  void eligibilityUnavailabilityDoesNotRemoveReviewsFromReadiness() throws Exception {
    assertThat(get("/actuator/health/readiness").statusCode()).isEqualTo(200);
    var eligibility = get("/actuator/health/reviewEligibility");
    assertThat(eligibility.statusCode()).isEqualTo(503);
    assertThat(eligibility.body()).contains("\"status\":\"UNKNOWN\"");
    assertThat(get("/reviews/feedback-options").statusCode()).isEqualTo(200);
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
    var bands = List.of("1_2_STARS", "3_STARS", "4_5_STARS");
    var expectedCodes =
        Map.of(
            "SERVICE",
                List.of(
                    "SERVICE_SLOW",
                    "SERVICE_FOOD_POOR",
                    "SERVICE_ADEQUATE",
                    "SERVICE_FOOD_OK",
                    "SERVICE_FOOD_DELICIOUS",
                    "SERVICE_CONVENIENT"),
            "FRIENDLINESS",
                List.of(
                    "STAFF_RUDE",
                    "STAFF_UNHELPFUL",
                    "STAFF_POLITE",
                    "STAFF_AVAILABLE",
                    "STAFF_WELCOMING",
                    "STAFF_HELPFUL"),
            "ROOM",
                List.of(
                    "ROOM_DIRTY",
                    "ROOM_NOISY",
                    "ROOM_BASIC",
                    "ROOM_AS_PICTURED",
                    "ROOM_CLEAN",
                    "ROOM_COMFORTABLE"));
    for (var entry : expectedCodes.entrySet()) {
      var category = catalogue.path(entry.getKey());
      assertThat(category.propertyNames()).containsExactlyInAnyOrderElementsOf(bands);
      for (int index = 0; index < bands.size(); index++) {
        var band = category.path(bands.get(index));
        assertThat(band.isArray()).isTrue();
        assertThat(band.size()).isEqualTo(2);
        assertThat(
                List.of(
                    band.get(0).path("optionCode").asString(),
                    band.get(1).path("optionCode").asString()))
            .containsExactlyInAnyOrderElementsOf(
                entry.getValue().subList(index * 2, index * 2 + 2));
        for (var option : band) {
          assertThat(option.propertyNames()).containsExactlyInAnyOrder("optionCode", "label");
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
