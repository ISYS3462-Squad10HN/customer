package io.roomscanner.customer.reviews.application;

import static org.assertj.core.api.Assertions.assertThat;

import io.roomscanner.customer.reviews.application.port.ReviewEligibilityAvailability;
import io.roomscanner.customer.reviews.application.port.ReviewShardRepository;
import io.roomscanner.customer.reviews.domain.BookingEligibilityEvidence;
import io.roomscanner.customer.reviews.domain.BookingEligibilityEvidence.ReservationStatus;
import java.io.ByteArrayInputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "spring.autoconfigure.exclude=org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration",
      "reviews.private-http.enabled=true",
      "reviews.private-http.gateway-secret=" + PrivateReviewHttpTest.SECRET,
      "reviews.private-http.cursor-key=test-only-cursor-key-not-valid-anywhere-else"
    })
class PrivateReviewHttpTest {
  static final String SECRET = "test-only-gateway-secret-not-valid-anywhere-else";
  private static final UUID OWNER = UUID.fromString("019af234-5100-7000-8d00-000000000002");
  private static final UUID OTHER = UUID.fromString("019af234-5100-7000-8d00-000000000003");
  private static final String PROVIDER = "10b585c2-146d-4be1-aefb-bffe77ba0749";
  private static final JsonMapper JSON = new JsonMapper();
  private static final AtomicBoolean available = new AtomicBoolean();

  @LocalServerPort int port;
  @Autowired ReviewShardRepository primary;
  private final HttpClient client =
      HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();

  @TestConfiguration
  static class Fixture {
    @Bean
    ReviewShardRepository syntheticPrimary() {
      return new ReviewPersistenceChecks.FakeShard();
    }

    @Bean
    ReviewEligibilityAvailability eligibilityGate() {
      return available::get;
    }
  }

  @BeforeEach
  void caughtUp() {
    available.set(true);
  }

  @Test
  void ownsEveryReadAndMutationAndArchivesWithoutExposingAnInternalRecord() throws Exception {
    UUID order = seed(OWNER, LocalDate.of(2025, 1, 1));
    String body = write(order);
    assertThat(send("POST", "/reviews", OWNER, false, body).statusCode()).isEqualTo(401);
    var created = send("POST", "/reviews", OWNER, true, body);
    assertThat(created.statusCode()).isEqualTo(201);
    assertThat(created.headers().firstValue("cache-control")).contains("no-store");
    var dto = JSON.readTree(created.body());
    assertThat(dto.propertyNames())
        .containsExactlyInAnyOrder(
            "reviewId",
            "bookingId",
            "providerId",
            "overall",
            "subratings",
            "feedback",
            "comment",
            "createdAt",
            "updatedAt");
    UUID id = UUID.fromString(dto.path("reviewId").asString());
    assertThat(id.version()).isEqualTo(7);
    assertThat(dto.path("bookingId").asString()).isEqualTo(order.toString());
    String path = "/reviews/" + id;
    assertThat(send("GET", path, OTHER, true, "").statusCode()).isEqualTo(404);
    assertThat(send("PATCH", path, OTHER, true, "{\"overall\":4}").statusCode()).isEqualTo(404);
    assertThat(send("DELETE", path, OTHER, true, "").statusCode()).isEqualTo(404);
    assertThat(
            JSON.readTree(send("GET", "/reviews", OTHER, true, "").body()).path("items").isEmpty())
        .isTrue();
    var edited = send("PATCH", path, OWNER, true, "{\"overall\":4.0,\"comment\":null}");
    assertThat(edited.statusCode()).isEqualTo(200);
    assertThat(JSON.readTree(edited.body()).path("overall").asInt()).isEqualTo(4);
    assertThat(JSON.readTree(edited.body()).path("comment").isNull()).isTrue();
    assertThat(send("POST", "/reviews", OWNER, true, body).statusCode()).isEqualTo(409);
    var archived = send("DELETE", path, OWNER, true, "");
    assertThat(archived.statusCode()).isEqualTo(204);
    assertThat(archived.body()).isEmpty();
    assertThat(send("GET", path, OWNER, true, "").statusCode()).isEqualTo(404);
    assertThat(send("GET", "/reviews", OWNER, true, "").body()).doesNotContain(id.toString());
    assertThat(send("POST", "/reviews", OWNER, true, body).statusCode()).isEqualTo(409);
  }

  @Test
  void distinguishesUnavailableEarlyAndForeignEvidenceWithoutWriting() throws Exception {
    UUID ready = seed(OWNER, LocalDate.of(2025, 1, 1));
    UUID early = seed(OWNER, LocalDate.of(2099, 1, 1));
    available.set(false);
    var pending = send("POST", "/reviews", OWNER, true, write(ready));
    assertThat(pending.statusCode()).isEqualTo(503);
    assertThat(pending.body())
        .contains("REVIEW_ELIGIBILITY_UNAVAILABLE")
        .doesNotContain(ready.toString());
    assertThat(send("GET", "/reviews", OWNER, true, "").statusCode()).isEqualTo(200);
    available.set(true);
    UUID unknown = UUID.randomUUID();
    var missing = send("POST", "/reviews", OTHER, true, write(unknown));
    assertThat(missing.statusCode()).isEqualTo(503);
    var missingError = JSON.readTree(missing.body());
    assertThat(missingError.path("code").asString()).isEqualTo("REVIEW_ELIGIBILITY_UNAVAILABLE");
    for (UUID order : new UUID[] {early, ready}) {
      var foreign = send("POST", "/reviews", OTHER, true, write(order));
      assertThat(foreign.statusCode()).isEqualTo(missing.statusCode());
      assertThat(foreign.headers().firstValue("cache-control")).contains("no-store");
      var foreignError = JSON.readTree(foreign.body());
      assertThat(foreignError.path("code")).isEqualTo(missingError.path("code"));
      assertThat(foreignError.path("message")).isEqualTo(missingError.path("message"));
      assertThat(foreignError.propertyNames())
          .containsExactlyInAnyOrder("code", "message", "traceId");
      assertThat(foreign.body()).doesNotContain("2099", OWNER.toString(), order.toString());
    }
    assertThat(
            JSON.readTree(send("GET", "/reviews", OTHER, true, "").body()).path("items").isEmpty())
        .isTrue();
    var date = send("POST", "/reviews", OWNER, true, write(early));
    assertThat(date.statusCode()).isEqualTo(422);
    assertThat(date.body()).contains("REVIEW_NOT_YET_ALLOWED", "2099-01-01");
    assertThat(send("POST", "/reviews", OWNER, true, write(ready)).statusCode()).isEqualTo(201);
  }

  @Test
  void crossSiteRequestIsRejectedWithContractUnauthorizedAndNeverWrites() throws Exception {
    UUID order = seed(OWNER, LocalDate.of(2025, 1, 1));
    var request =
        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/reviews"))
            .header("X-Customer-Id", OWNER.toString())
            .header("X-Reviews-Gateway", SECRET)
            .header("Sec-Fetch-Site", "cross-site")
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(write(order)))
            .build();
    var rejected = client.send(request, HttpResponse.BodyHandlers.ofString());
    assertThat(rejected.statusCode()).isEqualTo(401);
    assertThat(rejected.headers().firstValue("www-authenticate")).contains("Bearer");
    assertThat(send("POST", "/reviews", OWNER, true, write(order)).statusCode()).isEqualTo(201);
  }

  @Test
  void rejectsDuplicateKeysAndEnforcesWholeBodyLimitsBeforeMutation() throws Exception {
    UUID order = seed(OWNER, LocalDate.of(2025, 1, 1));
    String body = write(order);
    var duplicate =
        send(
            "POST",
            "/reviews",
            OWNER,
            true,
            body.replace("\"overall\":5", "\"overall\":5,\"overall\":4"));
    assertThat(duplicate.statusCode()).isEqualTo(400);
    assertThat(send("POST", "/reviews", OWNER, true, body + "{}").statusCode()).isEqualTo(400);
    assertThat(
            send(
                    "POST",
                    "/reviews",
                    OWNER,
                    true,
                    body.replace("\"overall\":5", "\"overall\":5,\"customerId\":\"spoof\""))
                .statusCode())
        .isEqualTo(400);
    String padded = body + " ".repeat(262144 - body.getBytes(StandardCharsets.UTF_8).length);
    assertThat(send("POST", "/reviews", OWNER, true, padded + " ", true, "identity").statusCode())
        .isEqualTo(413);
    assertThat(send("POST", "/reviews", OWNER, true, body, true, "gzip").statusCode())
        .isEqualTo(415);
    assertThat(send("POST", "/reviews", OWNER, true, padded, true, "identity").statusCode())
        .isEqualTo(201);
  }

  private UUID seed(UUID customer, LocalDate date) {
    UUID id = UUID.randomUUID();
    new ReviewEligibilityProjectionService(primary)
        .apply(
            new BookingEligibilityEvidence(
                id,
                customer,
                PROVIDER,
                1,
                ReservationStatus.CONFIRMED,
                date,
                ZoneId.of("Asia/Tokyo")));
    return id;
  }

  private static String write(UUID order) {
    return "{\"bookingId\":\"%s\",\"overall\":5,\"comment\":\"Good stay\"}".formatted(order);
  }

  private HttpResponse<String> send(
      String method, String path, UUID customer, boolean trusted, String body) throws Exception {
    return send(method, path, customer, trusted, body, false, "identity");
  }

  private HttpResponse<String> send(
      String method,
      String path,
      UUID customer,
      boolean trusted,
      String body,
      boolean chunked,
      String encoding)
      throws Exception {
    var bytes = body.getBytes(StandardCharsets.UTF_8);
    var publisher =
        body.isEmpty()
            ? HttpRequest.BodyPublishers.noBody()
            : chunked
                ? HttpRequest.BodyPublishers.ofInputStream(() -> new ByteArrayInputStream(bytes))
                : HttpRequest.BodyPublishers.ofByteArray(bytes);
    var request =
        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
            .timeout(Duration.ofSeconds(10))
            .header("X-Customer-Id", customer.toString())
            .header(
                "Content-Type",
                method.equals("PATCH") ? "application/merge-patch+json" : "application/json")
            .header("Content-Encoding", encoding)
            .method(method, publisher);
    if (trusted) request.header("X-Reviews-Gateway", SECRET);
    return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
  }
}
