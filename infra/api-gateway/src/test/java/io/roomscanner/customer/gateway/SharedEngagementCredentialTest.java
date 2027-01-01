package io.roomscanner.customer.gateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.when;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import reactor.core.publisher.Mono;

@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "roomscanner.gateway.access-key=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
      "GATEWAY_EVENT_SECRET=shared-test-credential",
      "GATEWAY_NOTIFICATION_SECRET=shared-test-credential",
      "eureka.client.enabled=false"
    })
class SharedEngagementCredentialTest {
  @LocalServerPort int port;
  @MockitoBean ReactiveStringRedisTemplate revocations;

  @Test
  void sharedCredentialsDisableOnlyEngagementHops() throws Exception {
    when(revocations.countExistingKeys(anyCollection())).thenReturn(Mono.just(0L));
    var http = HttpClient.newHttpClient();
    String base = "http://127.0.0.1:" + port;
    var token =
        TestTokens.seal(TestTokens.customer(UUID.randomUUID(), Instant.now()), new byte[32]);
    var health = HttpRequest.newBuilder(URI.create(base + "/actuator/health")).GET().build();
    assertThat(http.send(health, HttpResponse.BodyHandlers.discarding()).statusCode())
        .isEqualTo(200);
    for (var path : new String[] {"/api/events", "/api/notifications"}) {
      var request =
          HttpRequest.newBuilder(URI.create(base + path))
              .header("Authorization", "Bearer " + token)
              .GET()
              .build();
      assertThat(http.send(request, HttpResponse.BodyHandlers.discarding()).statusCode())
          .isEqualTo(503);
    }
  }
}
