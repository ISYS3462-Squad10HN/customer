package io.roomscanner.customer.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.core.io.buffer.DataBufferUtils;
import org.springframework.web.server.WebFilter;
import reactor.core.publisher.Mono;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ReviewBodyLimitTest {
  private static final AtomicInteger writes = new AtomicInteger();
  private static final HttpClient client =
      HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
  @LocalServerPort private int port;

  // A last-in-chain probe, never a production route. Count dispatch before reading any bytes.
  @TestConfiguration
  static class Probe {
    @Bean
    @org.springframework.core.annotation.Order(org.springframework.core.Ordered.LOWEST_PRECEDENCE)
    WebFilter writeProbe() {
      return (exchange, chain) -> {
        writes.incrementAndGet();
        return DataBufferUtils.join(exchange.getRequest().getBody(), 400000)
            .flatMap(body -> exchange.getResponse().writeWith(Mono.just(body)));
      };
    }
  }

  private HttpResponse<byte[]> send(
      String path, String method, int length, boolean streamed, String encoding) throws Exception {
    String json = "{\"comment\":\"東京\"}";
    var bytes =
        (json + " ".repeat(length - json.getBytes(StandardCharsets.UTF_8).length))
            .getBytes(StandardCharsets.UTF_8);
    var body =
        streamed
            ? HttpRequest.BodyPublishers.ofInputStream(() -> new ByteArrayInputStream(bytes))
            : HttpRequest.BodyPublishers.ofByteArray(bytes);
    var response =
        client.send(
            HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .header(
                    "Content-Type",
                    method.equals("PATCH") ? "application/merge-patch+json" : "application/json")
                .header("Content-Encoding", encoding)
                .timeout(Duration.ofSeconds(10))
                .method(method, body)
                .build(),
            HttpResponse.BodyHandlers.ofByteArray());
    if (response.statusCode() == 200) assertThat(response.body()).isEqualTo(bytes);
    return response;
  }

  @Test
  void checksCompleteUtf8BeforeDispatch() throws Exception {
    for (var method : new String[] {"POST", "PATCH"}) {
      var path =
          method.equals("POST")
              ? "/api/reviews"
              : "/api/reviews/0194e07e-8a21-7bd0-8c15-1e33cb4d0021";
      for (var streamed : new boolean[] {false, true}) {
        for (int length : new int[] {262143, 262144}) {
          int before = writes.get();
          assertThat(send(path, method, length, streamed, "identity").statusCode()).isEqualTo(200);
          assertThat(writes.get()).isEqualTo(before + 1);
        }
        int before = writes.get();
        var refused = send(path, method, 262145, streamed, "identity");
        assertThat(refused.statusCode()).isEqualTo(413);
        assertThat(refused.headers().firstValue("content-type")).contains("application/json");
        assertThat(new String(refused.body(), StandardCharsets.UTF_8))
            .contains("PAYLOAD_TOO_LARGE", "traceId", "Shorten it")
            .doesNotContain("東京");
        assertThat(writes.get()).isEqualTo(before);
      }
    }
  }

  @Test
  void rejectsEncodedWritesAndLeavesOtherPathsAlone() throws Exception {
    int before = writes.get();
    var refused = send("/api/reviews", "POST", 100, false, "gzip");
    assertThat(refused.statusCode()).isEqualTo(415);
    assertThat(refused.headers().firstValue("content-type")).contains("application/json");
    assertThat(new String(refused.body(), StandardCharsets.UTF_8))
        .contains("UNSUPPORTED_MEDIA_TYPE", "message", "traceId");
    assertThat(writes.get()).isEqualTo(before);
    assertThat(send("/api/avatar", "POST", 262145, true, "identity").statusCode()).isEqualTo(200);
    assertThat(send("/api/reviews", "GET", 30, false, "identity").statusCode()).isEqualTo(200);
  }
}
