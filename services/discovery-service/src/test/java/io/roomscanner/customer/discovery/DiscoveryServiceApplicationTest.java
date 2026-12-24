package io.roomscanner.customer.discovery;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;

@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    useMainMethod = SpringBootTest.UseMainMethod.ALWAYS,
    properties =
        "spring.autoconfigure.exclude=org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration")
class DiscoveryServiceApplicationTest {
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
  void searchWithoutAnInstalledCatalogueFailsInsteadOfServingFixtureData() throws Exception {
    var response = get("/providers/search?city=Tokyo&country=JP&cityCode=JP-TYO");
    assertThat(response.statusCode()).isEqualTo(503);
    assertThat(response.body())
        .contains("SEARCH_UNAVAILABLE", "catalogue", "NOT_CONNECTED", "traceId");
    assertThat(response.headers().firstValue("Cache-Control")).contains("no-store");
  }

  @Test
  void missingPartnerAdapterReturnsUnavailableForSearchListAndColdLink() throws Exception {
    String list = "/providers/01a1f640-bc00-7cf6-bcad-121d5cd73071/rooms";
    String detail = list + "/01a1f640-bc00-7cf6-bcad-121d5cd73072";
    var search = get("/providers/search?city=Hanoi&country=VN&cityCode=VN-HAN");
    assertThat(search.statusCode()).isEqualTo(503);
    assertThat(search.body()).contains("SEARCH_UNAVAILABLE", "catalogue", "NOT_CONNECTED");
    for (String path : java.util.List.of(list, detail)) {
      var response = get(path + "?cityCode=VN-HAN");
      assertThat(response.statusCode()).isEqualTo(503);
      assertThat(response.body()).contains("SERVICE_UNAVAILABLE", "traceId");
      assertThat(response.headers().firstValue("Cache-Control")).contains("no-store");
      assertThat(get(path + "?cityCode=BAD").statusCode()).isEqualTo(400);
    }
  }

  private HttpResponse<String> get(String path) throws Exception {
    var request =
        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
            .timeout(Duration.ofSeconds(5))
            .GET()
            .build();

    return client.send(request, HttpResponse.BodyHandlers.ofString());
  }

  @Test
  void roomRoutesDoNotServeFixtureDataWhenTheCatalogueIsAbsent() throws Exception {
    String list = "/providers/01a1f640-bc00-7cf6-bcad-121d5cd73071/rooms";
    for (String path : java.util.List.of(list, list + "/01a1f640-bc00-7cf6-bcad-121d5cd73072")) {
      var reply = get(path + "?cityCode=JP-TYO");
      assertThat(reply.statusCode()).isEqualTo(503);
      assertThat(reply.body()).contains("SERVICE_UNAVAILABLE", "traceId").doesNotContain("Tokyo");
    }
  }
}
