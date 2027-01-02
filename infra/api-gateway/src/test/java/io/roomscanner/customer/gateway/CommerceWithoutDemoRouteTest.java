package io.roomscanner.customer.gateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.test.context.ActiveProfiles;
import reactor.core.publisher.Mono;

/** The payment rules hold without the demo, and its helper routes disappear. */
@ActiveProfiles(value = "commerce", inheritProfiles = false)
class CommerceWithoutDemoRouteTest extends CommercePaymentRouteTest {
  @Test
  void customerRoutesNeedASession() throws Exception {
    for (var path :
        new String[] {
          "../booking-quotes",
          "../bookings",
          "../bookings/a",
          "../bookings/recovery",
          "../memberships/me"
        }) assertThat(send("GET", path, null).statusCode()).as(path).isEqualTo(401);
  }

  @Test
  void identityIsRouted() throws Exception {
    // No Identity instance is registered here: a missing route would answer 404 instead.
    for (var path :
        new String[] {"../auth/registrations", "../auth/sessions", "../auth/tokens/refresh"})
      assertThat(send("POST", path, null).statusCode()).as(path).isEqualTo(503);
    assertThat(send("DELETE", "../auth/sessions/current", null).statusCode()).isEqualTo(503);
  }

  @Test
  void demoHelpersAreNotRouted() throws Exception {
    var token = TestTokens.seal(TestTokens.customer(CUSTOMER, Instant.now()), new byte[32]);

    for (var path : new String[] {"../demo/partner", "../demo/recover", "../providers/a/rooms"})
      assertThat(send("GET", path, token).statusCode()).as(path).isEqualTo(404);
    for (var path : new String[] {"../demo/payments/a/decline", "../demo/payments/a/confirm"})
      assertThat(send("POST", path, token).statusCode()).as(path).isEqualTo(404);
  }

  @Test
  void theCurrentQuoteRouteStillForwardsToCommerce() throws Exception {
    var token = TestTokens.seal(TestTokens.customer(CUSTOMER, Instant.now()), new byte[32]);
    await()
        .atMost(Duration.ofSeconds(20))
        .untilAsserted(
            () -> {
              var response = send("POST", "../booking-quotes", token);
              assertThat(response.statusCode()).isEqualTo(200);
              assertThat(response.headers().firstValue("X-Forwarded-Path"))
                  .contains("/booking-quotes");
              var recovery = send("GET", "../bookings/recovery?quoteId=" + CUSTOMER, token);
              assertThat(recovery.statusCode()).isEqualTo(200);
              assertThat(recovery.headers().firstValue("X-Forwarded-Path"))
                  .contains("/bookings/recovery");
              assertThat(recovery.headers().firstValue("X-Seen-Customer"))
                  .contains(CUSTOMER.toString());
              assertThat(response.headers().firstValue("X-Seen-Customer"))
                  .contains(CUSTOMER.toString());
            });
  }

  @Test
  void theLimitOfACustomerKeepsTheSessionRules() throws Exception {
    var customer = UUID.randomUUID();
    var token = TestTokens.seal(TestTokens.customer(customer, Instant.now()), new byte[32]);
    await()
        .atMost(Duration.ofSeconds(20))
        .untilAsserted(
            () -> {
              var other =
                  TestTokens.seal(
                      TestTokens.customer(UUID.randomUUID(), Instant.now()), new byte[32]);
              assertThat(send("GET", "../bookings", other).statusCode()).isEqualTo(200);
            });

    // Neither answer may use up what the customer has after a new sign-in.
    when(revocations.countExistingKeys(anyCollection())).thenReturn(Mono.just(1L));
    assertThat(send("GET", "../bookings", token).statusCode()).isEqualTo(401);
    when(revocations.countExistingKeys(anyCollection()))
        .thenReturn(Mono.error(new RedisConnectionFailureException("synthetic outage")));
    assertThat(send("GET", "../bookings", token).statusCode()).isEqualTo(503);

    when(revocations.countExistingKeys(anyCollection())).thenReturn(Mono.just(0L));
    for (int i = 0; i < 120; i++) {
      assertThat(send("GET", "../bookings", token).statusCode()).as("request %s", i).isEqualTo(200);
    }
    var refused = send("GET", "../bookings", token);
    assertThat(refused.statusCode()).isEqualTo(429);
    assertThat(refused.headers().firstValue("Retry-After")).isPresent();
    assertThat(refused.headers().firstValue("X-Forwarded-Path")).isEmpty();
  }
}
