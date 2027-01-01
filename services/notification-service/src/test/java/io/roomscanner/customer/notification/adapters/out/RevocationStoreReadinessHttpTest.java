package io.roomscanner.customer.notification.adapters.out;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import reactor.core.publisher.Mono;

@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "notification.revocation-health.enabled=true",
      "management.health.redis.enabled=false",
      "management.endpoint.health.group.readiness.include=readinessState,revocationStore",
      "spring.autoconfigure.exclude=org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration"
    })
class RevocationStoreReadinessHttpTest {
  private static final String KEY = "identity:revoked:00000000-0000-0000-0000-000000000000";
  @LocalServerPort int port;
  @MockitoBean ReactiveStringRedisTemplate redis;

  @Test
  void readinessRequiresTheRestrictedLookup() throws Exception {
    when(redis.hasKey(KEY)).thenReturn(Mono.just(false), Mono.error(new IllegalStateException()));
    var up = readiness();
    assertThat(up.statusCode()).isEqualTo(200);
    assertThat(up.body()).doesNotContain(KEY);
    var down = readiness();
    assertThat(down.statusCode()).isEqualTo(503);
    assertThat(down.body()).doesNotContain(KEY);
  }

  private HttpResponse<String> readiness() throws Exception {
    var request =
        HttpRequest.newBuilder(
                URI.create("http://127.0.0.1:" + port + "/actuator/health/readiness"))
            .timeout(Duration.ofSeconds(5))
            .GET()
            .build();
    return HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
  }
}
