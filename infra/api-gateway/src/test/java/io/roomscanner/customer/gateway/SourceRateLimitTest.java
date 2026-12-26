package io.roomscanner.customer.gateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import reactor.core.publisher.Mono;

class SourceRateLimitTest {
  private static final String INGRESS = ", 10.0.0.2";
  private static final List<String> PROXIES = List.of("10.0.0.2", " 10.0.0.3/32", "fd00::3");

  /** Starts near the end of the range, because System.nanoTime may be any value and wrap. */
  private final AtomicLong now = new AtomicLong(Long.MAX_VALUE - Duration.ofSeconds(5).toNanos());

  private final AtomicInteger forwarded = new AtomicInteger();
  private final SourceRateLimit limit = new SourceRateLimit(3, 2, PROXIES, now::get);

  @Test
  void acceptsTheLimitInAnySixtySecondsAndSaysWhenToTryAgain() {
    accepted("203.0.113.7"); // 0 s
    advance(10_000);
    accepted("203.0.113.7"); // 10 s
    advance(10_000);
    accepted("203.0.113.7"); // 20 s
    advance(10_000);
    refused("203.0.113.7", 30);
    advance(29_500);
    // Refused requests did not extend the wait.
    refused("203.0.113.7", 1);
    advance(500);
    accepted("203.0.113.7"); // 60 s: the first one has left the window
    refused("203.0.113.7", 10);
    advance(60_000);
    for (int i = 0; i < 3; i++) accepted("203.0.113.7");
    refused("203.0.113.7", 60);
  }

  @Test
  void countsTheAddressTheIngressSawAndNotTheOnesTheBrowserSent() {
    for (int i = 0; i < 3; i++) accepted("192.0.2." + i + ", 203.0.113.7");
    refused("192.0.2.9, 203.0.113.7", 60);

    accepted("203.0.113.8");
    accepted("203.0.113.7, 203.0.113.9");
  }

  @Test
  void countsAnIpv6NetworkOnce() {
    accepted("2001:db8:1:2::1");
    accepted("2001:db8:1:2:ffff::2");
    accepted("2001:DB8:1:2::3");
    refused("2001:db8:1:2:abcd::4", 60);
    accepted("2001:db8:1:3::1");
  }

  @Test
  void usesTheConnectionWithoutAProxy() {
    for (int i = 0; i < 3; i++) assertThat(status(direct("127.0.0.1"))).isNull();
    assertThat(status(direct("127.0.0.1"))).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
    assertThat(status(direct("127.0.0.2"))).isNull();
    for (int i = 0; i < 3; i++) assertThat(status(direct(null))).isNull();
    assertThat(status(direct(null))).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
  }

  @Test
  void ignoresWhatAnUnknownPeerSaysAboutItsClient() {
    for (int i = 0; i < 3; i++) {
      assertThat(status(exchange("198.51.100.4", "203.0.113." + i + INGRESS))).isNull();
    }
    assertThat(status(exchange("198.51.100.4", "203.0.113.9" + INGRESS)))
        .isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
    accepted("203.0.113.9");
  }

  @Test
  void aCustomerWhoSkipsTheIngressCannotChooseAnAddress() {
    // Only the web server is in front, so the last entry is the customer and the rest is forged.
    for (int i = 0; i < 3; i++) {
      assertThat(status(exchange("10.0.0.3", "192.0.2." + i + ", 203.0.113.7"))).isNull();
    }
    assertThat(status(exchange("10.0.0.3", "192.0.2.9, 203.0.113.7")))
        .isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
    assertThat(status(exchange("10.0.0.3", "203.0.113.7"))).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
    assertThat(status(exchange("10.0.0.3", "203.0.113.8"))).isNull();
  }

  /** The web container and the ingress share private networks with things that are no proxy. */
  @Test
  void aPrivateAddressIsNotAProxyUnlessItIsNamed() {
    // Straight to the gateway.
    for (int i = 0; i < 3; i++) {
      assertThat(status(exchange("10.0.0.9", "203.0.113." + i))).isNull();
    }
    assertThat(status(exchange("10.0.0.9", "203.0.113.9"))).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
    // Through the web server, which appended the caller it saw.
    for (int i = 0; i < 3; i++) {
      assertThat(status(exchange("10.0.0.3", "203.0.113." + i + ", 10.0.0.8"))).isNull();
    }
    assertThat(status(exchange("10.0.0.3", "203.0.113.9, 10.0.0.8")))
        .isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
    accepted("203.0.113.9");
  }

  @Test
  void believesNobodyWithoutNamedProxies() {
    var closed = new SourceRateLimit(3, 2, List.of(), now::get);
    for (String peer : List.of("127.0.0.1", "10.0.0.3", "fd00::3", "198.51.100.4")) {
      for (int i = 0; i < 3; i++) {
        assertThat(status(closed, exchange(peer, "203.0.113." + i + INGRESS))).as(peer).isNull();
      }
      assertThat(status(closed, exchange(peer, "203.0.113.9" + INGRESS)))
          .as(peer)
          .isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
    }
  }

  @Test
  void goesBackThroughNoMoreThanTheConfiguredProxies() {
    var one = new SourceRateLimit(1, 1, PROXIES, now::get);
    // One proxy is expected, so its peer is the customer, even if that is a proxy's address.
    assertThat(status(one, exchange("10.0.0.3", "203.0.113.7" + INGRESS))).isNull();
    assertThat(status(one, exchange("10.0.0.3", "203.0.113.8" + INGRESS)))
        .isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
    assertThat(status(one, exchange("fd00::3", "203.0.113.7"))).isNull();
  }

  @Test
  void countsTheProxyThatSentNoUsableAddress() {
    for (String text : new String[] {"unknown", "example.test", ""}) accepted(text);
    refused("another.test", 60);
    // An address left of the unusable entry is not believed either.
    refused("203.0.113.7, ", 60);
    // The chain ends at the same proxy.
    assertThat(status(exchange("10.0.0.3", "10.0.0.2"))).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
    accepted("203.0.113.7");
  }

  @Test
  void onlyReusesASlotWhenItsLastAcceptedRequestExpires() {
    String active = "203.0.113.7";
    String firstToExpire = "203.0.113.8";
    accepted(active);
    for (int i = 0; i < 3; i++) accepted(firstToExpire);
    advance(10_000);
    accepted(active);
    accepted(active);
    for (int i = 0; i < SourceRateLimit.MAX_SOURCES - 2; i++) {
      accepted("10.1." + i / 256 + "." + i % 256);
    }

    refused("10.2.0.1", 50);
    refused(firstToExpire, 50); // Refusal must not move the first expiry.
    accepted("10.1.0.0"); // Known sources can still use their remaining allowance.
    advance(49_999);
    refused("10.2.0.2", 1);
    refused(active, 1);

    advance(1);
    accepted("10.2.0.1"); // Only firstToExpire has an entirely empty window.
    refused("10.2.0.2", 10);
    accepted(active);
    refused(active, 10); // The two accepts at 10 s still count.
    advance(10_000);
    accepted("10.2.0.2");
  }

  @Test
  void neverAcceptsMoreThanTheLimitAtTheSameTime() throws Exception {
    var ready = new CountDownLatch(20);
    var start = new CountDownLatch(1);
    try (var pool = Executors.newFixedThreadPool(20)) {
      for (int i = 0; i < 20; i++) {
        pool.submit(
            () -> {
              ready.countDown();
              start.await();
              return status(through("203.0.113.7"));
            });
      }
      ready.await();
      start.countDown();
    }
    assertThat(forwarded).hasValue(3);
  }

  @Test
  void refusesASettingThatWouldBlockEveryoneOrTrustTheBrowser() {
    assertThatThrownBy(() -> new SourceRateLimit(0, 2, PROXIES, now::get))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new SourceRateLimit(10, 0, PROXIES, now::get))
        .isInstanceOf(IllegalArgumentException.class);
    for (String peer :
        List.of(
            "anywhere",
            "",
            "localhost",
            "web/32",
            "0.0.0.0/0",
            "::/0",
            "10.0.0.0/x",
            "10.0.0.0/33")) {
      assertThatThrownBy(() -> new SourceRateLimit(10, 2, List.of(peer), now::get))
          .as(peer)
          .isInstanceOf(IllegalArgumentException.class);
    }
  }

  private void accepted(String addresses) {
    int before = forwarded.get();
    assertThat(status(through(addresses))).as(addresses).isNull();
    assertThat(forwarded).hasValue(before + 1);
  }

  private void refused(String addresses, long retryAfter) {
    int before = forwarded.get();
    var exchange = through(addresses);

    assertThat(status(exchange)).as(addresses).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
    assertThat(forwarded).hasValue(before);
    var response = exchange.getResponse();
    assertThat(response.getHeaders().getFirst("Retry-After")).isEqualTo("" + retryAfter);
    assertThat(response.getHeaders().getCacheControl()).isEqualTo("no-store");
    assertThat(response.getBodyAsString().block())
        .matches(
            "\\{\"code\":\"RATE_LIMITED\",\"message\":\"[^\"]+\",\"traceId\":\"[0-9a-f-]{36}\"}");
  }

  /** The browser's own values, then the address the ingress saw, then the ingress itself. */
  private static MockServerWebExchange through(String addresses) {
    return exchange("10.0.0.3", addresses + INGRESS);
  }

  private static MockServerWebExchange direct(String peer) {
    return exchange(peer, null);
  }

  private static MockServerWebExchange exchange(String peer, String forwardedFor) {
    var request = MockServerHttpRequest.post("/api/auth/sessions");
    if (peer != null) request.remoteAddress(new InetSocketAddress(peer, 40000));
    if (forwardedFor != null) request.header("X-Forwarded-For", forwardedFor);
    return MockServerWebExchange.from(request);
  }

  private HttpStatus status(MockServerWebExchange exchange) {
    return status(limit, exchange);
  }

  private HttpStatus status(SourceRateLimit limit, MockServerWebExchange exchange) {
    limit
        .filter(exchange, forward -> Mono.fromRunnable(forwarded::incrementAndGet))
        .block(Duration.ofSeconds(5));
    var status = exchange.getResponse().getStatusCode();
    return status == null ? null : HttpStatus.valueOf(status.value());
  }

  private void advance(long millis) {
    now.addAndGet(Duration.ofMillis(millis).toNanos());
  }
}
