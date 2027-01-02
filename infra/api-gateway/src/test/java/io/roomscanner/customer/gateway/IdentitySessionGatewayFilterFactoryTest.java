package io.roomscanner.customer.gateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.roomscanner.customer.gateway.IdentitySessionGatewayFilterFactory.Access;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import reactor.core.publisher.Mono;

class IdentitySessionGatewayFilterFactoryTest {
  private static final byte[] KEY = new byte[32];
  private static final Instant NOW = Instant.parse("2026-12-19T15:00:00Z");
  private static final UUID CUSTOMER = UUID.fromString("019af234-5100-7000-8d00-00000000000a");
  private static final UUID SESSION = UUID.randomUUID();
  private static final UUID TOKEN_ID = UUID.randomUUID();

  private final ReactiveStringRedisTemplate redis = mock(ReactiveStringRedisTemplate.class);
  private final AtomicReference<Instant> time = new AtomicReference<>(NOW);
  private final AtomicReference<ServerHttpRequest> forwarded = new AtomicReference<>();
  private IdentitySessionGatewayFilterFactory factory;

  @BeforeEach
  void setUp() {
    for (int i = 0; i < KEY.length; i++) KEY[i] = (byte) i;
    var clock = mock(Clock.class);
    when(clock.instant()).thenAnswer(invocation -> time.get());
    factory =
        new IdentitySessionGatewayFilterFactory(
            Base64.getEncoder().encodeToString(KEY), redis, clock);
    when(redis.countExistingKeys(anyCollection())).thenReturn(Mono.just(0L));
  }

  @Test
  void forwardsOnlyTheVerifiedCustomerAndDropsTheBearerToken() {
    var exchange =
        exchange(
            MockServerHttpRequest.get("/api/bookings")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token(claims()))
                .header("X-Customer-Id", UUID.randomUUID().toString()));

    run(exchange);

    assertThat(forwarded.get()).isNotNull();
    assertThat(forwarded.get().getHeaders().get("X-Customer-Id"))
        .containsExactly(CUSTOMER.toString());
    assertThat(forwarded.get().getHeaders().containsHeader(HttpHeaders.AUTHORIZATION)).isFalse();
    verify(redis)
        .countExistingKeys(List.of("identity:revoked:" + SESSION, "identity:revoked:" + TOKEN_ID));
  }

  @Test
  void refusesASpoofedCustomerHeaderWithoutAToken() {
    var exchange =
        exchange(
            MockServerHttpRequest.get("/api/bookings")
                .header("X-Customer-Id", CUSTOMER.toString()));

    run(exchange);

    assertRejected(exchange, HttpStatus.UNAUTHORIZED, "UNAUTHORIZED");
    assertThat(exchange.getResponse().getHeaders().getFirst(HttpHeaders.WWW_AUTHENTICATE))
        .isEqualTo("Bearer");
    verify(redis, never()).countExistingKeys(anyCollection());
  }

  @Test
  void refusesATokenSealedWithAnotherKey() {
    byte[] other = KEY.clone();
    other[0] ^= 1;
    var exchange = bearer(token(claims(), other));

    run(exchange);

    assertRejected(exchange, HttpStatus.UNAUTHORIZED, "UNAUTHORIZED");
  }

  @Test
  void refusesATamperedToken() {
    String[] parts = token(claims()).split("\\.", -1);
    // First ciphertext character: all six of its bits are significant, unlike the last one.
    parts[3] = (parts[3].charAt(0) == 'A' ? "B" : "A") + parts[3].substring(1);
    var exchange = bearer(String.join(".", parts));

    run(exchange);

    assertRejected(exchange, HttpStatus.UNAUTHORIZED, "UNAUTHORIZED");
  }

  @Test
  void refusesATokenAtItsExpirySecondButAcceptsItOneSecondBefore() {
    var atExpiry = claims();
    atExpiry.put("exp", NOW.getEpochSecond());
    var expired = bearer(token(atExpiry));
    run(expired);
    assertRejected(expired, HttpStatus.UNAUTHORIZED, "UNAUTHORIZED");

    var justValid = claims();
    justValid.put("exp", NOW.getEpochSecond() + 1);
    run(bearer(token(justValid)));
    assertThat(forwarded.get()).isNotNull();
  }

  @Test
  void refusesToForwardWhenTheSessionExpiresWhileRevocationIsChecked() {
    Instant expiry = NOW.plusSeconds(1);
    var expiring = claims();
    expiring.put("exp", expiry.getEpochSecond());
    when(redis.countExistingKeys(anyCollection()))
        .thenReturn(
            Mono.fromSupplier(
                () -> {
                  time.set(expiry);
                  return 0L;
                }));
    var exchange = bearer(token(expiring));

    run(exchange);

    assertRejected(exchange, HttpStatus.UNAUTHORIZED, "UNAUTHORIZED");
    assertThat(forwarded.get()).isNull();
    verify(redis)
        .countExistingKeys(List.of("identity:revoked:" + SESSION, "identity:revoked:" + TOKEN_ID));
  }

  @Test
  void forwardsWhenTheRevocationCheckFinishesJustBeforeExpiry() {
    Instant expiry = NOW.plusSeconds(1);
    var expiring = claims();
    expiring.put("exp", expiry.getEpochSecond());
    when(redis.countExistingKeys(anyCollection()))
        .thenReturn(
            Mono.fromSupplier(
                () -> {
                  time.set(expiry.minusNanos(1));
                  return 0L;
                }));

    run(bearer(token(expiring)));

    assertThat(forwarded.get()).isNotNull();
  }

  @Test
  void refusesAForeignIssuerOrIncompleteClaims() {
    var foreign = claims();
    foreign.put("iss", "someone-else");
    var foreignExchange = bearer(token(foreign));
    run(foreignExchange);
    assertRejected(foreignExchange, HttpStatus.UNAUTHORIZED, "UNAUTHORIZED");

    var noSession = claims();
    noSession.remove("sid");
    var incomplete = bearer(token(noSession));
    run(incomplete);
    assertRejected(incomplete, HttpStatus.UNAUTHORIZED, "UNAUTHORIZED");
  }

  @Test
  void refusesACustomerIdentifierInANonCanonicalSpelling() {
    // UUID.fromString accepts "1-1-1-1-1"; one customer must have exactly one spelling.
    for (String spelling : List.of("1-1-1-1-1", CUSTOMER.toString().toUpperCase())) {
      var odd = claims();
      odd.put("sub", spelling);
      var exchange = bearer(token(odd));
      run(exchange);
      assertRejected(exchange, HttpStatus.UNAUTHORIZED, "UNAUTHORIZED");
    }
  }

  @Test
  void refusesARoleOtherThanCustomer() {
    var admin = claims();
    admin.put("role", "ADMIN");
    var exchange = bearer(token(admin));

    run(exchange);

    assertRejected(exchange, HttpStatus.FORBIDDEN, "FORBIDDEN");
  }

  @Test
  void refusesARevokedSessionOrToken() {
    when(redis.countExistingKeys(anyCollection())).thenReturn(Mono.just(1L));
    var exchange = bearer(token(claims()));

    run(exchange);

    assertRejected(exchange, HttpStatus.UNAUTHORIZED, "UNAUTHORIZED");
  }

  @Test
  void answers503WhenTheRevocationStoreCannotBeReached() {
    when(redis.countExistingKeys(anyCollection()))
        .thenReturn(Mono.error(new RedisConnectionFailureException("down")));
    var exchange = bearer(token(claims()));

    run(exchange);

    assertRejected(exchange, HttpStatus.SERVICE_UNAVAILABLE, "SERVICE_UNAVAILABLE");
  }

  @Test
  void aMissingPrivateHopCredentialFailsClosedAfterSessionValidation() {
    var exchange = bearer(token(claims()));
    factory
        .verifiedPrivate(Access.CUSTOMER, "X-Event-Gateway", "")
        .filter(
            exchange,
            next -> {
              forwarded.set(next.getRequest());
              return Mono.empty();
            })
        .block();
    assertRejected(exchange, HttpStatus.SERVICE_UNAVAILABLE, "SERVICE_UNAVAILABLE");
    assertThat(forwarded.get()).isNull();
    assertThatThrownBy(() -> factory.verifiedPrivate(Access.CUSTOMER, "X-Other", "secret"))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void aHundredInboxReconnectsCanWaitForTheFirstHealthyRedisConnection() throws Exception {
    var start = new CountDownLatch(1);
    var filter = factory.verifiedPrivate(Access.CUSTOMER, "X-Notification-Gateway", "test-secret");
    var authorization = "Bearer " + token(claims());
    var requests =
        java.util.stream.IntStream.range(0, 100)
            .mapToObj(
                i ->
                    exchange(
                        MockServerHttpRequest.get("/api/notifications/stream")
                            .header(HttpHeaders.AUTHORIZATION, authorization)))
            .toList();
    when(redis.countExistingKeys(anyCollection()))
        .thenAnswer(
            call -> {
              if (!start.await(5, TimeUnit.SECONDS))
                throw new AssertionError("request thread blocked");
              return Mono.just(0L);
            });
    // Hold the first connection until every reconnect has subscribed, without timing sleeps.
    CompletableFuture<?>[] pending;
    try {
      pending =
          requests.stream()
              .map(
                  request ->
                      filter
                          .filter(
                              request,
                              next -> {
                                next.getResponse().setStatusCode(HttpStatus.OK);
                                return next.getResponse().setComplete();
                              })
                          .toFuture())
              .toArray(CompletableFuture<?>[]::new);
    } finally {
      start.countDown();
    }
    CompletableFuture.allOf(pending).get(5, TimeUnit.SECONDS);
    assertThat(
            requests.stream()
                .filter(r -> r.getResponse().getStatusCode() == HttpStatus.SERVICE_UNAVAILABLE)
                .count())
        .isZero();
    assertThat(requests)
        .allSatisfy(r -> assertThat(r.getResponse().getStatusCode()).isEqualTo(HttpStatus.OK));
  }

  @Test
  void aBlockedFirstConnectionLeavesTheRequestThreadFreeAndFailsClosed() throws Exception {
    var started = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var exchange = bearer(token(claims()));
    when(redis.countExistingKeys(anyCollection()))
        .thenAnswer(
            invocation -> {
              started.countDown();
              if (!release.await(8, TimeUnit.SECONDS)) throw new AssertionError("stalled caller");
              return Mono.just(0L);
            });
    try {
      var response =
          factory
              .verifiedPrivate(Access.CUSTOMER, "X-Notification-Gateway", "test-secret")
              .filter(
                  exchange,
                  next -> {
                    forwarded.set(next.getRequest());
                    return Mono.empty();
                  })
              .toFuture();
      assertThat(started.await(3, TimeUnit.SECONDS)).isTrue();
      response.get(4, TimeUnit.SECONDS);
      assertRejected(exchange, HttpStatus.SERVICE_UNAVAILABLE, "SERVICE_UNAVAILABLE");
      assertThat(forwarded.get()).isNull();
    } finally {
      release.countDown();
    }
  }

  @Test
  void aSilentRevocationPublisherTimesOutAndTheNextRequestCanRecover() {
    when(redis.countExistingKeys(anyCollection()))
        .thenReturn(Mono.never())
        .thenReturn(Mono.just(0L));
    var exchange = bearer(token(claims()));
    run(exchange);
    assertRejected(exchange, HttpStatus.SERVICE_UNAVAILABLE, "SERVICE_UNAVAILABLE");
    assertThat(forwarded.get()).isNull();
    run(bearer(token(claims())));
    assertThat(forwarded.get()).isNotNull();
  }

  @AfterEach
  void closeLookups() {
    factory.closeLookups();
  }

  @Test
  void refusesMalformedAuthorizationHeaders() {
    for (String value :
        List.of("Basic abc", "Bearer ", "Bearer a.b.c", "Bearer " + "x".repeat(20))) {
      var exchange =
          exchange(
              MockServerHttpRequest.get("/api/bookings").header(HttpHeaders.AUTHORIZATION, value));
      run(exchange);
      assertRejected(exchange, HttpStatus.UNAUTHORIZED, "UNAUTHORIZED");
    }
  }

  @Test
  void refusesToStartWithoutAUsableKey() {
    assertThatThrownBy(
            () ->
                new IdentitySessionGatewayFilterFactory("", redis, Clock.systemUTC())
                    .apply(new Object()))
        .isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(
            () ->
                new IdentitySessionGatewayFilterFactory(
                    Base64.getEncoder().encodeToString(new byte[16]), redis, Clock.systemUTC()))
        .isInstanceOf(IllegalArgumentException.class);
  }

  private void run(MockServerWebExchange exchange) {
    forwarded.set(null);
    factory
        .apply(new Object())
        .filter(
            exchange,
            next -> {
              forwarded.set(next.getRequest());
              return Mono.empty();
            })
        .block(Duration.ofSeconds(5));
  }

  private static void assertRejected(
      MockServerWebExchange exchange, HttpStatus status, String code) {
    assertThat(exchange.getResponse().getStatusCode()).isEqualTo(status);
    assertThat(exchange.getResponse().getBodyAsString().block()).contains("\"code\":\"" + code);
    assertThat(exchange.getResponse().getHeaders().getCacheControl()).isEqualTo("no-store");
  }

  private MockServerWebExchange bearer(String token) {
    return exchange(
        MockServerHttpRequest.get("/api/bookings")
            .header(HttpHeaders.AUTHORIZATION, "Bearer " + token));
  }

  private static MockServerWebExchange exchange(MockServerHttpRequest.BaseBuilder<?> request) {
    return MockServerWebExchange.from(request);
  }

  private static Map<String, Object> claims() {
    Map<String, Object> claims = new LinkedHashMap<>();
    claims.put("iss", "roomscanner-customer-portal");
    claims.put("sub", CUSTOMER.toString());
    claims.put("role", "CUSTOMER");
    claims.put("email", "avery@example.test");
    claims.put("amr", "pwd");
    claims.put("iat", NOW.getEpochSecond() - 60);
    claims.put("exp", NOW.getEpochSecond() + 840);
    claims.put("jti", TOKEN_ID.toString());
    claims.put("sid", SESSION.toString());
    return claims;
  }

  private static String token(Map<String, Object> claims) {
    return token(claims, KEY);
  }

  private static String token(Map<String, Object> claims, byte[] key) {
    return TestTokens.seal(claims, key);
  }
}
