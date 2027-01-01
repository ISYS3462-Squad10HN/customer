package io.roomscanner.customer.gateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.when;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import reactor.core.publisher.Mono;

/** A valid session is not a promise that an owning service or its private hop is ready. */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "spring.cloud.discovery.enabled=false",
      "eureka.client.enabled=false",
      "GATEWAY_COMMERCE_SECRET=",
      "roomscanner.gateway.access-key=" + CommercePaymentRouteTest.ACCESS_KEY
    })
class EngagementOutageTest {
  @LocalServerPort int port;
  @MockitoBean ReactiveStringRedisTemplate revocations;

  @Test
  void validSessionWithoutServiceOrCommerceCredentialFailsClosed() throws Exception {
    when(revocations.countExistingKeys(anyCollection())).thenReturn(Mono.just(0L));
    String token =
        TestTokens.seal(TestTokens.customer(UUID.randomUUID(), Instant.now()), new byte[32]);
    try (var client = HttpClient.newHttpClient()) {
      for (String path : List.of("/events", "/notifications/stream", "/memberships/me")) {
        var request =
            HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api" + path))
                .timeout(Duration.ofSeconds(10))
                .header("Authorization", "Bearer " + token)
                .header("Last-Event-ID", UUID.randomUUID().toString())
                .GET()
                .build();
        var response = client.send(request, HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).as(path).isEqualTo(503);
        assertThat(response.headers().firstValue("Cache-Control")).contains("no-store");
        assertThat(response.body()).contains("SERVICE_UNAVAILABLE");
      }
    }
  }
}
