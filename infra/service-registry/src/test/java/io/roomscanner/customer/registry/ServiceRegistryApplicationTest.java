package io.roomscanner.customer.registry;

import static org.assertj.core.api.Assertions.assertThat;

import com.netflix.eureka.cluster.PeerEurekaNodes;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;

@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    useMainMethod = SpringBootTest.UseMainMethod.ALWAYS,
    properties = "REGISTRY_PASSWORD=test-registry-password")
class ServiceRegistryApplicationTest {
  @LocalServerPort private int port;

  @Autowired private PeerEurekaNodes peers;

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
  void requiresAuthenticationForRegistry() throws Exception {
    var response = get("/eureka/apps");

    assertThat(response.statusCode()).isEqualTo(401);
  }

  @Test
  void doesNotTreatItselfAsAnotherRegistry() {
    assertThat(peers.getPeerEurekaNodes()).isEmpty();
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
