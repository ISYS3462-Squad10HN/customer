package io.roomscanner.customer.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.InetSocketAddress;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import reactor.core.publisher.Mono;

class RequestRateLimitTest {
  private static final Instant NOW = Instant.parse("2026-12-30T04:00:00Z");
  private static final byte[] KEY = new byte[32];
  private static final byte[] OTHER_KEY = new byte[32];
  private static final UUID AVERY = UUID.randomUUID();
  private static final UUID MINH = UUID.randomUUID();
  private static final String ROOMS = "/api/hotels";

  static {
    OTHER_KEY[0] = 1;
  }

  private final AtomicLong nanos = new AtomicLong();
  private final AtomicInteger forwarded = new AtomicInteger();
  private final RequestRateLimit limit = limit(Base64.getEncoder().encodeToString(KEY));

  private RequestRateLimit limit(String key) {
    return new RequestRateLimit(
        key, 4, 2, 1, List.of("10.0.0.2"), Clock.fixed(NOW, ZoneOffset.UTC), nanos::get);
  }

  @Test
  void aCustomerHasOneAllowanceAcrossTokensAndAddresses() {
    for (int i = 0; i < 4; i++) {
      accepted(ROOMS, "203.0.113." + i, token(AVERY));
    }
    refused(ROOMS, "203.0.113.9", token(AVERY));

    // Another customer behind the same address, and visitors there, are not affected.
    accepted(ROOMS, "203.0.113.1", token(MINH));
    accepted(ROOMS, "203.0.113.1", null);

    nanos.addAndGet(Duration.ofSeconds(60).toNanos());
    accepted(ROOMS, "203.0.113.9", token(AVERY));
  }

  @Test
  void everybodyElseCountsByAddress() {
    accepted(ROOMS, "203.0.113.1", null);
    accepted("/api/events", "203.0.113.1", null);
    refused(ROOMS, "203.0.113.1", null);
    accepted(ROOMS, "203.0.113.2", null);
  }

  @Test
  void aTokenThatIdentityDidNotSealOrThatExpiredOpensNoAllowance() {
    var expired = TestTokens.customer(AVERY, NOW.minus(Duration.ofHours(1)));
    accepted(ROOMS, "203.0.113.1", "Bearer " + TestTokens.seal(expired, KEY));
    accepted(
        ROOMS,
        "203.0.113.1",
        "Bearer " + TestTokens.seal(TestTokens.customer(AVERY, NOW), OTHER_KEY));
    for (String forged : List.of("Bearer a.b.c.d.e", "Bearer " + UUID.randomUUID(), "Basic x")) {
      refused(ROOMS, "203.0.113.1", forged);
    }
    // None of them used up the customer's own allowance.
    for (int i = 0; i < 4; i++) {
      accepted(ROOMS, "203.0.113.1", token(AVERY));
    }
  }

  @Test
  void withoutTheKeyATokenCountsByAddress() {
    var keyless = limit("");
    for (int i = 0; i < 2; i++) {
      assertThat(status(keyless, ROOMS, "203.0.113.1", token(AVERY))).isNull();
    }
    assertThat(status(keyless, ROOMS, "203.0.113.1", token(MINH)))
        .isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
  }

  @Test
  void leavesTheAuthRoutesAndSignedWebhooksToTheirOwnChecks() {
    for (int i = 0; i < 6; i++) {
      accepted("/api/auth/sessions", "203.0.113.1", null);
      accepted("/api/webhooks/payments/stripe", "203.0.113.1", null);
    }
    // They do not use up the general allowance either.
    accepted(ROOMS, "203.0.113.1", null);
  }

  private static String token(UUID customer) {
    return "Bearer " + TestTokens.seal(TestTokens.customer(customer, NOW), KEY);
  }

  private void accepted(String path, String address, String authorization) {
    int before = forwarded.get();
    assertThat(status(limit, path, address, authorization)).isNull();
    assertThat(forwarded).hasValue(before + 1);
  }

  private void refused(String path, String address, String authorization) {
    int before = forwarded.get();
    var exchange = exchange(path, address, authorization);
    run(limit, exchange);
    assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
    assertThat(exchange.getResponse().getHeaders().getFirst(HttpHeaders.RETRY_AFTER))
        .isEqualTo("60");
    assertThat(exchange.getResponse().getBodyAsString().block())
        .contains("\"code\":\"RATE_LIMITED\"");
    assertThat(forwarded).hasValue(before);
  }

  private Object status(RequestRateLimit limit, String path, String address, String token) {
    var exchange = exchange(path, address, token);
    run(limit, exchange);
    return exchange.getResponse().getStatusCode();
  }

  private void run(RequestRateLimit limit, MockServerWebExchange exchange) {
    limit
        .filter(
            exchange,
            next -> {
              forwarded.incrementAndGet();
              return Mono.empty();
            })
        .block();
  }

  private static MockServerWebExchange exchange(String path, String address, String token) {
    var request =
        MockServerHttpRequest.get(path)
            .remoteAddress(new InetSocketAddress("10.0.0.2", 1))
            .header("X-Forwarded-For", address);
    if (token != null) {
      request.header(HttpHeaders.AUTHORIZATION, token);
    }
    return MockServerWebExchange.from(request);
  }
}
