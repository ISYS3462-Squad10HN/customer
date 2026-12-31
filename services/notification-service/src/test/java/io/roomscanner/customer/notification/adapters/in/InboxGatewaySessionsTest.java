package io.roomscanner.customer.notification.adapters.in;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.server.ResponseStatusException;

class InboxGatewaySessionsTest {
  @Test
  void registrationIsOptInAndRequiresANamedReader() {
    var runner =
        new org.springframework.boot.test.context.runner.WebApplicationContextRunner()
            .withUserConfiguration(InboxGatewaySessions.Registration.class)
            .withBean(
                org.springframework.data.redis.core.ReactiveStringRedisTemplate.class,
                () -> mock(org.springframework.data.redis.core.ReactiveStringRedisTemplate.class));
    runner.run(ctx -> assertThat(ctx.containsBean("inboxSessions")).isFalse());
    var enabled =
        runner.withPropertyValues(
            "notification.gateway-session.enabled=true", "GATEWAY_NOTIFICATION_SECRET=fixture");
    enabled
        .withPropertyValues(
            "spring.data.redis.username=notification-reader", "spring.data.redis.password=")
        .run(
            ctx ->
                assertThat(ctx.getStartupFailure())
                    .hasRootCauseInstanceOf(IllegalStateException.class));
    enabled = enabled.withPropertyValues("spring.data.redis.password=fixture-password");
    enabled
        .withPropertyValues(
            "spring.data.redis.username=notification-reader",
            "spring.data.redis.url=redis://localhost")
        .run(
            ctx ->
                assertThat(ctx.getStartupFailure())
                    .hasRootCauseInstanceOf(IllegalStateException.class));
    enabled
        .withPropertyValues("spring.data.redis.username=default")
        .run(
            ctx ->
                assertThat(ctx.getStartupFailure())
                    .hasRootCauseInstanceOf(IllegalStateException.class));
    enabled
        .withPropertyValues("spring.data.redis.username=notification-reader")
        .run(ctx -> assertThat(ctx.getBean(NotificationController.Sessions.class)).isNotNull());
  }

  @Test
  void registeredAdapterClosesOnRevocationOrLookupFailure() {
    replace("X-Session-Expires-At", Long.toString(Instant.now().plusSeconds(300).getEpochSecond()));
    var redis = mock(org.springframework.data.redis.core.ReactiveStringRedisTemplate.class);
    var keys = List.of("identity:revoked:" + SID, "identity:revoked:" + TOKEN);
    when(redis.countExistingKeys(keys))
        .thenReturn(reactor.core.publisher.Mono.just(0L))
        .thenReturn(reactor.core.publisher.Mono.just(1L))
        .thenReturn(reactor.core.publisher.Mono.empty());
    var adapter =
        new InboxGatewaySessions.Registration()
            .inboxSessions(request, redis, "fixture", "reader", "fixture-password", "");
    var session = adapter.current();
    assertThat(session.get()).isEqualTo(USER);
    assertThat(session.get()).isNull();
    unavailable(adapter);
  }

  private static final UUID USER = UUID.randomUUID();
  private static final UUID SID = UUID.randomUUID();
  private static final UUID TOKEN = UUID.randomUUID();
  private static final Clock CLOCK = Clock.fixed(Instant.ofEpochSecond(100), ZoneOffset.UTC);
  private final MockHttpServletRequest request = new MockHttpServletRequest();

  @BeforeEach
  void headers() {
    request.addHeader("X-Customer-Id", USER.toString());
    request.addHeader("X-Customer-Role", "CUSTOMER");
    request.addHeader("X-Session-Id", SID.toString());
    request.addHeader("X-Token-Id", TOKEN.toString());
    request.addHeader("X-Session-Expires-At", "101");
    request.addHeader("X-Notification-Gateway", "fixture");
  }

  private void replace(String name, String value) {
    request.removeHeader(name);
    request.addHeader(name, value);
  }

  private InboxGatewaySessions adapter(InboxGatewaySessions.Revocations store) {
    return new InboxGatewaySessions(request, "fixture", CLOCK, store);
  }

  @Test
  void capturesOriginalIdentityAndChecksBothKeysEveryPoll() {
    var count = new AtomicLong();
    var keysSeen = new ArrayList<List<String>>();
    var session =
        adapter(
                keys -> {
                  keysSeen.add(keys);
                  return count.get();
                })
            .current();
    replace("X-Customer-Id", UUID.randomUUID().toString());
    assertThat(session.get()).isEqualTo(USER);
    count.incrementAndGet();
    assertThat(session.get()).isNull();
    var expected = List.of("identity:revoked:" + SID, "identity:revoked:" + TOKEN);
    assertThat(keysSeen).containsExactly(expected, expected);
  }

  @Test
  void expiresWhileRevocationReadIsPending() {
    Clock clock = mock(Clock.class);
    when(clock.instant()).thenReturn(CLOCK.instant(), Instant.ofEpochSecond(101));
    var session = new InboxGatewaySessions(request, "fixture", clock, keys -> 0L).current();
    assertThat(session.get()).isNull();
  }

  @Test
  void expiredDoesNotConsultStore() {
    replace("X-Session-Expires-At", "100");
    assertThat(
            adapter(
                    keys -> {
                      throw new AssertionError();
                    })
                .current()
                .get())
        .isNull();
  }

  @Test
  void unavailableAndMissingResultsAreNeverTreatedAsActive() {
    unavailable(adapter(keys -> null));
    unavailable(
        adapter(
            keys -> {
              throw new IllegalStateException("private");
            }));
  }

  private void unavailable(InboxGatewaySessions sessions) {
    var session = sessions.current();
    assertThatThrownBy(session::get)
        .isInstanceOfSatisfying(
            ResponseStatusException.class,
            ex -> {
              assertThat(ex.getStatusCode().value()).isEqualTo(503);
              assertThat(ex.getMessage()).doesNotContain("private");
            });
  }

  @ParameterizedTest
  @CsvSource({
    "X-Customer-Id,1-2-3-4-5",
    "X-Notification-Gateway,wrong",
    "X-Customer-Role,ADMIN",
    "X-Session-Id,invalid",
    "X-Token-Id,invalid",
    "X-Session-Expires-At,1.1",
    "Authorization,Bearer",
    "Cookie,refresh=fixture",
    "X-Event-Gateway,fixture"
  })
  void invalidHop(String name, String value) {
    replace(name, value);
    refused();
  }

  @Test
  void missingCredential() {
    request.removeHeader("X-Notification-Gateway");
    refused();
  }

  @Test
  void ambiguousIdentity() {
    request.addHeader("X-Customer-Id", USER.toString());
    refused();
  }

  private void refused() {
    assertThatThrownBy(adapter(keys -> 0L)::current)
        .isInstanceOfSatisfying(
            ResponseStatusException.class,
            ex -> assertThat(ex.getStatusCode().value()).isEqualTo(401));
  }
}
