package io.roomscanner.customer.gateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.net.InetSocketAddress;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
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
  private final AtomicReference<Instant> time = new AtomicReference<>(NOW);
  private final ReactiveStringRedisTemplate redis = mock(ReactiveStringRedisTemplate.class);
  private final RequestRateLimit limit = limit(Base64.getEncoder().encodeToString(KEY));

  private RequestRateLimit limit(String key) {
    var clock = mock(Clock.class);
    when(clock.instant()).thenAnswer(invocation -> time.get());
    return new RequestRateLimit(
        new CustomerSessions(key, redis, clock), 4, 2, 1, List.of("10.0.0.2"), nanos::get);
  }

  @BeforeEach
  void noSessionIsRevoked() {
    when(redis.countExistingKeys(anyCollection())).thenReturn(Mono.just(0L));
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
    // None of them asked the session store or used up the customer's own allowance.
    verify(redis, never()).countExistingKeys(anyCollection());
    hasAFullAllowance(AVERY);
  }

  @Test
  void aRevokedSessionCountsByAddress() {
    var claims = TestTokens.customer(AVERY, NOW);
    when(redis.countExistingKeys(
            List.of(
                "identity:revoked:" + claims.get("sid"), "identity:revoked:" + claims.get("jti"))))
        .thenReturn(Mono.just(1L));
    countsByAddress("Bearer " + TestTokens.seal(claims, KEY));
    // Signing out in one browser leaves the customer's other sessions their allowance.
    hasAFullAllowance(AVERY);
  }

  @Test
  void aSessionThatCannotBeCheckedCountsByAddress() {
    for (Mono<Long> failure :
        List.<Mono<Long>>of(
            Mono.error(new RedisConnectionFailureException("synthetic outage")), Mono.empty())) {
      when(redis.countExistingKeys(anyCollection())).thenReturn(failure);
      countsByAddress(token(AVERY));
      nanos.addAndGet(Duration.ofSeconds(60).toNanos());
    }
    when(redis.countExistingKeys(anyCollection())).thenReturn(Mono.just(0L));
    hasAFullAllowance(AVERY);
  }

  @Test
  void aSessionThatExpiresDuringTheCheckCountsByAddress() {
    var expiring = TestTokens.customer(AVERY, NOW);
    Instant expiry = NOW.plusSeconds(1);
    expiring.put("exp", expiry.getEpochSecond());
    when(redis.countExistingKeys(anyCollection()))
        .thenReturn(
            Mono.fromSupplier(
                () -> {
                  time.set(expiry);
                  return 0L;
                }));
    countsByAddress("Bearer " + TestTokens.seal(expiring, KEY));
    hasAFullAllowance(AVERY);
  }

  @Test
  void anotherRoleCountsByAddress() {
    var admin = TestTokens.customer(AVERY, NOW);
    admin.put("role", "ADMIN");
    countsByAddress("Bearer " + TestTokens.seal(admin, KEY));
    verify(redis, never()).countExistingKeys(anyCollection());
    hasAFullAllowance(AVERY);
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

  /** Two requests fit, like for a visitor without a token at the same address. */
  private void countsByAddress(String authorization) {
    accepted(ROOMS, "203.0.113.1", authorization);
    accepted(ROOMS, "203.0.113.1", null);
    refused(ROOMS, "203.0.113.1", authorization);
    refused(ROOMS, "203.0.113.1", null);
  }

  private void hasAFullAllowance(UUID customer) {
    time.set(NOW);
    for (int i = 0; i < 4; i++) {
      accepted(ROOMS, "203.0.113.1", token(customer));
    }
    refused(ROOMS, "203.0.113.1", token(customer));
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
