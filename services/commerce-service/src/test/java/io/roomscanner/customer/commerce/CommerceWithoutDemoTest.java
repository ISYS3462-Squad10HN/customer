package io.roomscanner.customer.commerce;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.stripe.net.Webhook;
import io.roomscanner.customer.commerce.application.DemoPaymentProcessor;
import io.roomscanner.customer.commerce.application.PaymentPort;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.convention.TestBean;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Commerce as a customer meets it: Stripe's reply is mocked, and no fixture can answer. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@org.springframework.test.annotation.DirtiesContext(
    classMode = org.springframework.test.annotation.DirtiesContext.ClassMode.AFTER_CLASS)
@ActiveProfiles("commerce")
class CommerceWithoutDemoTest extends CommerceDatabaseTest {
  private static final String SECRET = UUID.randomUUID().toString();
  private static final String GATEWAY_KEY = UUID.randomUUID().toString();
  private static final String OWNER = "019af234-5100-7000-8d00-00000000000a";
  private static final String STRANGER = "019af234-5100-7000-8d00-00000000000b";
  private static final String WEBHOOK = "/webhooks/payments/stripe";
  private static final JsonMapper JSON = new JsonMapper();

  private final HttpClient client = HttpClient.newHttpClient();
  private final Instant capturedAt = Instant.now().truncatedTo(ChronoUnit.SECONDS);
  @LocalServerPort int port;
  @TestBean DemoPaymentProcessor stripe;

  static DemoPaymentProcessor stripe() {
    var bean = org.mockito.Mockito.mock(DemoPaymentProcessor.class);
    when(bean.account()).thenReturn("acct_test");
    when(bean.acceptsCardTokens()).thenReturn(true);
    return bean;
  }

  @DynamicPropertySource
  static void configure(DynamicPropertyRegistry properties) {
    properties.add("spring.datasource.url", CommerceWithoutDemoTest::databaseUrl);
    properties.add("spring.datasource.username", () -> "postgres");
    properties.add("commerce.webhook.secret", () -> SECRET);
    properties.add("commerce.premium.checkout-origin", () -> "https://portal.example");
    properties.add("commerce.stripe.publishable-key", () -> "pk_test_fixture");
    properties.add("GATEWAY_COMMERCE_SECRET", () -> GATEWAY_KEY);
  }

  private static String databaseUrl() {
    return "jdbc:postgresql://127.0.0.1:" + POSTGRES.getPort() + "/postgres";
  }

  @BeforeEach
  void stripeAccount() {
    org.mockito.Mockito.reset(stripe);
    when(stripe.account()).thenReturn("acct_test");
    when(stripe.acceptsCardTokens()).thenReturn(true);
  }

  private JsonNode send(HttpRequest.Builder request, int status) throws Exception {
    var response =
        client.send(
            request.timeout(Duration.ofSeconds(10)).build(), HttpResponse.BodyHandlers.ofString());
    assertThat(response.statusCode()).as(response.body()).isEqualTo(status);
    return response.body().isEmpty() ? null : JSON.readTree(response.body());
  }

  private HttpRequest.Builder request(String path) {
    return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path));
  }

  private HttpRequest.Builder as(String customer, String path) {
    return request(path)
        .header("X-Commerce-Gateway", GATEWAY_KEY)
        .header("X-Customer-Id", customer)
        .header("Idempotency-Key", UUID.randomUUID().toString())
        .header("Content-Type", "application/json");
  }

  private static HttpRequest.BodyPublisher body(Object value) throws Exception {
    return HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(value));
  }

  private String startPremium() throws Exception {
    var checkout =
        send(
            as(OWNER, "/memberships/premium/checkout")
                .POST(body(Map.of("returnPath", "/account/premium"))),
            201);
    var id = checkout.get("paymentId").asString();
    assertThat(checkout.get("checkoutUrl").asString())
        .isEqualTo("https://portal.example/account/premium?paymentId=" + id);
    return id;
  }

  private void deliver(String payment, String eventId, int status) throws Exception {
    var event =
        """
        {"type":"payment_intent.succeeded","livemode":false,"id":"%2$s",
         "data":{"object":{"id":"pi_1","status":"succeeded","amount_received":10000,
         "currency":"usd","metadata":{"attemptId":"%1$s"}}}}
        """
            .formatted(payment, eventId);
    send(
        request(WEBHOOK)
            .header("Content-Type", "application/json")
            .header(
                "Stripe-Signature",
                Webhook.Signature.generateSignatureHeader(
                    event, SECRET, Instant.now().getEpochSecond()))
            .POST(HttpRequest.BodyPublishers.ofString(event)),
        status);
  }

  private void stripeHasCaptured(String payment) {
    when(stripe.lookup(eq(UUID.fromString(payment)), any()))
        .thenReturn(
            Optional.of(
                new PaymentPort.Result("SUCCESS", "pi_1", "acct_test", "USD", 10000, capturedAt)));
  }

  private String tier(String customer) throws Exception {
    return send(as(customer, "/memberships/me").GET(), 200).get("tier").asString();
  }

  @Test
  void replayedStripeEventsActivateOneYearOnly() throws Exception {
    var payment = startPremium();
    assertThat(tier(OWNER)).isEqualTo("STANDARD");
    deliver(payment, "evt_early", 503); // Stripe has no capture to verify yet.
    assertThat(
            jdbc.queryForObject(
                "select count(*) from commerce_inbox where source='stripe'", Integer.class))
        .isZero();
    assertThat(tier(OWNER)).isEqualTo("STANDARD");

    stripeHasCaptured(payment);
    deliver(payment, "evt_early", 204);
    var active = send(as(OWNER, "/memberships/me").GET(), 200);
    assertThat(active.get("tier").asString()).isEqualTo("PREMIUM");
    assertThat(Instant.parse(active.get("validUntil").asString()))
        .isEqualTo(capturedAt.atOffset(ZoneOffset.UTC).plusYears(1).toInstant());

    deliver(payment, "evt_early", 204);
    deliver(payment, "evt_second_delivery", 204);
    assertThat(send(as(OWNER, "/memberships/me").GET(), 200)).isEqualTo(active);
    assertThat(tier(STRANGER)).isEqualTo("STANDARD");
    assertThat(
            jdbc.queryForObject(
                "select count(*) from commerce_inbox where source='stripe'", Integer.class))
        .isEqualTo(2);
    assertThat(
            jdbc.queryForObject(
                "select count(*) from commerce_outbox where kind='MEMBERSHIP_ACTIVATED'",
                Integer.class))
        .isOne();
  }

  @Test
  void anExpiredMembershipReadsAsStandard() throws Exception {
    var payment = startPremium();
    stripeHasCaptured(payment);
    deliver(payment, "evt_1", 204);
    jdbc.update(
        """
        update commerce_payment
        set captured_at=now()-interval '2 years', valid_until=now()-interval '1 second'
        """);

    var expired = send(as(OWNER, "/memberships/me").GET(), 200);

    assertThat(expired.get("tier").asString()).isEqualTo("STANDARD");
    assertThat(expired.get("status").asString()).isEqualTo("EXPIRED");
  }

  @Test
  void onlyTheOwnerBehindTheGatewayReadsAPayment() throws Exception {
    var payment = "/payments/" + startPremium();

    assertThat(send(as(OWNER, payment).GET(), 200).get("status").asString())
        .isEqualTo("REQUIRES_ACTION");
    send(as(STRANGER, payment).GET(), 404);
    send(request(payment).header("X-Customer-Id", OWNER).GET(), 401);
    send(request(payment).header("X-Commerce-Gateway", GATEWAY_KEY).GET(), 401);
  }

  @Test
  void aForgedStripeSignatureChangesNothing() throws Exception {
    var payment = startPremium();
    stripeHasCaptured(payment);

    send(
        request(WEBHOOK)
            .header("Content-Type", "application/json")
            .header("Stripe-Signature", "t=1,v1=forged")
            .POST(body(Map.of("id", "evt_forged"))),
        401);

    assertThat(tier(OWNER)).isEqualTo("STANDARD");
  }

  @Test
  void noDemoEndpointIsServed() throws Exception {
    var payment = startPremium();
    for (var path :
        new String[] {
          "/demo/payments/" + payment + "/confirm",
          "/demo/payments/" + payment + "/decline",
          "/demo/bookings/" + payment + "/outcome",
          "/demo/partner"
        }) send(as(OWNER, path).POST(body(Map.of("purpose", "PREMIUM"))), 404);
    // Commerce's own 404 names a code. This one comes from Spring, because no handler exists.
    assertThat(send(as(OWNER, "/demo/recover?quoteId=" + payment).GET(), 404).has("code"))
        .isFalse();
    assertThat(tier(OWNER)).isEqualTo("STANDARD");
  }

  @Test
  void recoveryRequiresTheGatewayAndDoesNotCacheOrCharge() throws Exception {
    var path = "/bookings/recovery?quoteId=" + UUID.randomUUID();
    send(request(path).GET(), 401);
    var response = client.send(as(OWNER, path).GET().build(), HttpResponse.BodyHandlers.ofString());
    assertThat(response.statusCode()).isEqualTo(404);
    assertThat(response.headers().firstValue("Cache-Control")).contains("no-store");
    assertThat(JSON.readTree(response.body()).get("code").asString()).isEqualTo("QUOTE_NOT_FOUND");
    send(as(OWNER, "/bookings/recovery?quoteId=invalid").GET(), 400);
    verify(stripe, never()).capture(any(), any(), any(), anyLong());
  }

  @Test
  void bookingStaysClosedUntilAProviderCanQuote() throws Exception {
    var refusal = send(as(OWNER, "/booking-quotes").POST(body(stay())), 503);

    assertThat(refusal.get("code").asString()).isEqualTo("SERVICE_UNAVAILABLE");
    assertThat(send(as(OWNER, "/bookings?group=PENDING_AND_ACTIVE").GET(), 200).get("items"))
        .isEmpty();
    send(as(OWNER, "/bookings/" + UUID.randomUUID()).GET(), 404);
    verify(stripe, never()).capture(any(), any(), any(), anyLong());
  }

  @Test
  void onlyACardFormTokenCanPayForABooking() throws Exception {
    for (var token : new String[] {"demo_success", "demo_lost", "pm_card_visa"}) {
      var refusal = send(as(OWNER, "/bookings").POST(body(checkout(token))), 400);
      assertThat(refusal.get("code").asString()).as(token).isEqualTo("VALIDATION_FAILED");
    }
    // The card form's token passes this check, then stops at the unknown quote or closed price.
    var request = as(OWNER, "/bookings").POST(body(checkout("ctoken_card")));
    var response =
        client.send(
            request.timeout(Duration.ofSeconds(10)).build(), HttpResponse.BodyHandlers.ofString());
    assertThat(response.statusCode()).isGreaterThanOrEqualTo(400);
    assertThat(response.body()).doesNotContain("VALIDATION_FAILED");
    verify(stripe, never()).capture(any(), any(), any(), anyLong());
  }

  @Test
  void normalPremiumRejectsUnavailableCardBeforeCreatingAnOrderAndKeepsKnownReplay()
      throws Exception {
    String path = "/memberships/premium/checkout";
    String key = "normal-premium-known-key";
    var payload = Map.of("returnPath", "/account/premium");
    when(stripe.acceptsCardTokens()).thenReturn(false);
    var denied = send(as(OWNER, path).setHeader("Idempotency-Key", key).POST(body(payload)), 409);
    assertThat(denied.get("code").asString()).isEqualTo("CARD_PAYMENTS_OFF");
    assertThat(
            jdbc.queryForObject(
                "select count(*) from commerce_payment where purpose='PREMIUM'", Integer.class))
        .isZero();
    assertThat(
            jdbc.queryForObject(
                "select count(*) from commerce_booking_request where operation='PREMIUM'",
                Integer.class))
        .isZero();

    when(stripe.acceptsCardTokens()).thenReturn(true);
    var accepted = send(as(OWNER, path).setHeader("Idempotency-Key", key).POST(body(payload)), 201);
    when(stripe.acceptsCardTokens()).thenReturn(false);
    assertThat(send(as(OWNER, path).setHeader("Idempotency-Key", key).POST(body(payload)), 201))
        .isEqualTo(accepted);
    assertThat(
            jdbc.queryForObject(
                "select count(*) from commerce_payment where purpose='PREMIUM'", Integer.class))
        .isOne();
    verify(stripe, never()).capture(any(), any(), any(), anyLong(), anyInt());
  }

  @Test
  void paymentRoutesAuthenticateAndNeverCache() throws Exception {
    var payment = "/payments/" + startPremium();
    when(stripe.acceptsCardTokens()).thenReturn(false);
    for (var path :
        new String[] {
          "/payments/config", payment + "/next-action", payment + "/verify", payment + "/card"
        }) {
      boolean post = path.endsWith("/verify") || path.endsWith("/card");
      var unauthenticated = request(path);
      var authenticated = as(OWNER, path);
      if (post) {
        unauthenticated.POST(body(Map.of()));
        authenticated.POST(
            body(path.endsWith("/card") ? Map.of("paymentMethodToken", "ctoken_card") : Map.of()));
      } else {
        unauthenticated.GET();
        authenticated.GET();
      }
      var refused = client.send(unauthenticated.build(), HttpResponse.BodyHandlers.ofString());
      assertThat(refused.statusCode()).isEqualTo(401);
      assertThat(refused.headers().firstValue("Cache-Control")).contains("no-store");
      var response = client.send(authenticated.build(), HttpResponse.BodyHandlers.ofString());
      assertThat(response.statusCode()).isEqualTo(post ? 409 : 200);
      assertThat(response.headers().firstValue("Cache-Control")).contains("no-store");
      if (path.endsWith("/config")) {
        var configuration = JSON.readTree(response.body());
        assertThat(configuration.get("publishableKey").isNull()).isTrue();
        assertThat(configuration.get("premiumCheckoutOrigin").isNull()).isTrue();
      }
    }
    send(as(STRANGER, payment + "/next-action").GET(), 404);
    send(as(STRANGER, payment + "/verify").POST(body(Map.of())), 404);
    send(
        as(STRANGER, payment + "/card").POST(body(Map.of("paymentMethodToken", "ctoken_card"))),
        404);
    send(as(OWNER, payment + "/verify").POST(body(Map.of("status", "CAPTURED"))), 400);
    for (var token : new String[] {"demo_success", "demo_lost", "pm_card_visa"})
      send(as(OWNER, payment + "/card").POST(body(Map.of("paymentMethodToken", token))), 400);
    verify(stripe, never()).capture(any(), any(), any(), anyLong(), anyInt());
    verify(stripe, never()).lookup(any(), any());
  }

  private static Map<String, Object> stay() {
    var arrival = LocalDate.now(ZoneOffset.UTC).plusDays(8);
    return Map.of(
        "providerId",
        UUID.randomUUID(),
        "roomId",
        UUID.randomUUID(),
        "cityCode",
        "JP-TYO",
        "checkInDate",
        arrival.toString(),
        "checkOutDate",
        arrival.plusDays(2).toString(),
        "adults",
        2,
        "children",
        0,
        "roomQuantity",
        1);
  }

  private static Map<String, Object> checkout(String token) {
    var request = new HashMap<String, Object>(stay());
    request.put("acceptedQuoteId", UUID.randomUUID().toString());
    request.put("paymentMethodToken", token);
    return request;
  }

  @Test
  void refusesToStartWithoutAStripeKey() {
    assertThatThrownBy(
            () ->
                new SpringApplicationBuilder(CommerceServiceApplication.class)
                    .profiles("commerce")
                    .run(
                        "--server.port=0",
                        "--spring.datasource.url=" + databaseUrl(),
                        "--spring.datasource.username=postgres",
                        "--commerce.webhook.secret=" + SECRET,
                        "--commerce.stripe.secret-key=",
                        "--GATEWAY_COMMERCE_SECRET=" + GATEWAY_KEY))
        .hasStackTraceContaining("Only a Stripe test-mode secret key is allowed");
  }
}
