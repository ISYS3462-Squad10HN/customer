package io.roomscanner.customer.commerce;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.stripe.net.Webhook;
import io.roomscanner.customer.commerce.adapters.out.StripePaymentAdapter;
import io.roomscanner.customer.commerce.application.PaymentPort;
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.json.JsonMapper;

class CommerceModeIsolationTest {
  private static final String SECRET = "synthetic-webhook-secret";
  private static final String GATEWAY = "synthetic-gateway-secret";
  private static final JsonMapper JSON = new JsonMapper();
  private final HttpClient client = HttpClient.newHttpClient();

  @Test
  void demoCapturedAndPendingCannotBecomeCommerceEvenWithoutMarker() throws Exception {
    try (var database =
        EmbeddedPostgres.builder().setServerConfig("listen_addresses", "127.0.0.1").start()) {
      var db = new JdbcTemplate(database.getPostgresDatabase());
      var member = UUID.randomUUID();
      var pendingCustomer = UUID.randomUUID();
      String paid;
      String pending;
      try (var demo = boot(database, "commerce-demo", true, null)) {
        paid = startPremium(demo, member);
        send(
            demo, member, "/demo/payments/" + paid + "/confirm", Map.of("purpose", "PREMIUM"), 204);
        assertThat(send(demo, member, "/memberships/me", null, 200).path("tier").asString())
            .isEqualTo("PREMIUM");
        pending = startPremium(demo, pendingCustomer);
        var fixture =
            demo.getBean(io.roomscanner.customer.commerce.application.DemoPaymentProcessor.class);
        var pendingCapture =
            fixture.capture(UUID.fromString(pending), "demo_pending", "USD", 10000L);
        demo.getBean(io.roomscanner.customer.commerce.application.BookingPaymentService.class)
            .confirm(UUID.fromString(pending), pendingCapture);
      }
      var stripe = stripe("acct_test");
      assertThatThrownBy(() -> boot(database, "commerce", true, stripe))
          .hasStackTraceContaining("Commerce database mode or processor account does not match");
      db.update("delete from commerce_database_identity");
      assertThatThrownBy(() -> boot(database, "commerce", true, stripe))
          .hasStackTraceContaining("Unmarked Commerce database contains existing records");
      assertThat(
              db.queryForObject(
                  "select status from commerce_payment where id=?::uuid", String.class, paid))
          .isEqualTo("CAPTURED");
      assertThat(
              db.queryForObject(
                  "select status from commerce_payment where id=?::uuid", String.class, pending))
          .isEqualTo("REQUIRES_ACTION");
      assertThat(
              db.queryForObject("select count(*) from commerce_database_identity", Integer.class))
          .isZero();
      verify(stripe, never()).capture(any(), any(), any(), anyLong());
    }
  }

  @Test
  void drainSurvivesRestartAndHeldSignedEventWithoutAnotherCharge() throws Exception {
    try (var database =
        EmbeddedPostgres.builder().setServerConfig("listen_addresses", "127.0.0.1").start()) {
      var db = new JdbcTemplate(database.getPostgresDatabase());
      var stripe = stripe("acct_test");
      var member = UUID.randomUUID();
      var unstarted = UUID.randomUUID();
      String payment;
      String untouched;
      var capturedAt = Instant.now().truncatedTo(ChronoUnit.SECONDS);
      try (var app = boot(database, "commerce", true, stripe)) {
        payment = startPremium(app, member);
        untouched = startPremium(app, unstarted);
        when(stripe.capture(eq(UUID.fromString(payment)), any(), eq("USD"), eq(10000L), eq(1)))
            .thenReturn(new PaymentPort.Result("PENDING", "pi_held", "acct_test", "USD", 10000L));
        send(
            app,
            member,
            "/payments/" + payment + "/card",
            Map.of("paymentMethodToken", "ctoken_test"),
            200);
        assertThat(send(app, member, "/memberships/me", null, 200).path("tier").asString())
            .isEqualTo("STANDARD");
      }
      assertThatThrownBy(() -> boot(database, "commerce-demo", false, null))
          .hasStackTraceContaining("Commerce database mode or processor account does not match");
      assertThatThrownBy(() -> boot(database, "commerce", false, stripe("acct_other")))
          .hasStackTraceContaining("Commerce database mode or processor account does not match");

      db.update(
          "update commerce_payment set capture_started_at=now()-interval '2 minutes' where id=?::uuid",
          payment);
      when(stripe.lookup(eq(UUID.fromString(payment)), eq("pi_held")))
          .thenReturn(
              Optional.of(
                  new PaymentPort.Result(
                      "SUCCESS", "pi_held", "acct_test", "USD", 10000L, capturedAt)));
      try (var draining = boot(database, "commerce", false, stripe)) {
        draining
            .getBean(io.roomscanner.customer.commerce.application.BookingPaymentService.class)
            .reconcileStale();
        // Before any retry by the customer. The background job may have claimed the payment first.
        verify(stripe, timeout(5000).atLeastOnce())
            .lookup(eq(UUID.fromString(payment)), eq("pi_held"));
        send(
            draining,
            UUID.randomUUID(),
            "/memberships/premium/checkout",
            Map.of("returnPath", "/account/premium"),
            503);
        send(
            draining,
            unstarted,
            "/payments/" + untouched + "/card",
            Map.of("paymentMethodToken", "ctoken_test"),
            503);
        send(
            draining,
            member,
            "/payments/" + payment + "/card",
            Map.of("paymentMethodToken", "ctoken_retry"),
            200);
        assertThat(
                send(draining, member, "/payments/" + payment, null, 200).path("status").asString())
            .isEqualTo("REQUIRES_ACTION");
        assertThat(send(draining, member, "/memberships/me", null, 200).path("tier").asString())
            .isEqualTo("STANDARD");
        deliver(draining, payment);
        deliver(draining, payment);
        assertThat(send(draining, member, "/memberships/me", null, 200).path("tier").asString())
            .isEqualTo("PREMIUM");
        assertThat(
                send(draining, member, "/payments/" + payment, null, 200).path("status").asString())
            .isEqualTo("CAPTURED");
      }
      verify(stripe, times(1)).capture(any(), any(), any(), anyLong(), anyInt());
      assertThat(
              db.queryForObject(
                  "select count(*) from commerce_inbox where source='stripe' and event_id='evt_held'",
                  Integer.class))
          .isEqualTo(1);
      assertThat(
              db.queryForObject(
                  "select count(*) from commerce_outbox where kind='MEMBERSHIP_ACTIVATED'",
                  Integer.class))
          .isEqualTo(1);
      assertThat(
              db.queryForObject(
                  "select capture_started_at is null from commerce_payment where id=?::uuid",
                  Boolean.class,
                  untouched))
          .isTrue();
      try (var draining = boot(database, "commerce", false, stripe)) {
        draining
            .getBean(io.roomscanner.customer.commerce.application.BookingPaymentService.class)
            .reconcileStale();
        deliver(draining, payment);
        assertThat(send(draining, member, "/memberships/me", null, 200).path("tier").asString())
            .isEqualTo("PREMIUM");
      }
      assertThat(
              db.queryForObject(
                  "select count(*) from commerce_outbox where kind='MEMBERSHIP_ACTIVATED'",
                  Integer.class))
          .isEqualTo(1);
    }
  }

  private static StripePaymentAdapter stripe(String account) {
    var stripe = mock(StripePaymentAdapter.class);
    when(stripe.account()).thenReturn(account);
    when(stripe.acceptsCardTokens()).thenReturn(true);
    return stripe;
  }

  private ConfigurableApplicationContext boot(
      EmbeddedPostgres database, String mode, boolean accepting, StripePaymentAdapter stripe) {
    var builder = new SpringApplicationBuilder(CommerceServiceApplication.class).profiles(mode);
    if (stripe != null) {
      builder.initializers(
          context ->
              context.addBeanFactoryPostProcessor(
                  factory -> factory.registerSingleton("stripePaymentAdapter", stripe)));
    }
    return builder.run(
        "--server.port=0",
        "--spring.datasource.url=jdbc:postgresql://127.0.0.1:" + database.getPort() + "/postgres",
        "--spring.datasource.username=postgres",
        "--commerce.webhook.secret=" + SECRET,
        "--GATEWAY_COMMERCE_SECRET=" + GATEWAY,
        "--commerce.stripe.secret-key=",
        "--commerce.stripe.publishable-key=pk_test_fixture",
        "--commerce.checkout.enabled=" + accepting,
        "--commerce.relay.enabled=false",
        "--spring.data.redis.repositories.enabled=false");
  }

  private String startPremium(ConfigurableApplicationContext app, UUID customer) throws Exception {
    return send(
            app,
            customer,
            "/memberships/premium/checkout",
            Map.of("returnPath", "/account/premium"),
            201)
        .path("paymentId")
        .asString();
  }

  private HttpRequest.Builder request(ConfigurableApplicationContext app, String path) {
    int port = ((WebServerApplicationContext) app).getWebServer().getPort();
    return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path));
  }

  private tools.jackson.databind.JsonNode send(
      ConfigurableApplicationContext app, UUID customer, String path, Object body, int status)
      throws Exception {
    var r =
        request(app, path)
            .header("X-Commerce-Gateway", GATEWAY)
            .header("X-Customer-Id", customer.toString())
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .header("Content-Type", "application/json");
    if (body == null) r.GET();
    else r.POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body)));
    var response = client.send(r.build(), HttpResponse.BodyHandlers.ofString());
    assertThat(response.statusCode()).as(response.body()).isEqualTo(status);
    return response.body().isEmpty() ? null : JSON.readTree(response.body());
  }

  private void deliver(ConfigurableApplicationContext app, String payment) throws Exception {
    var event =
        """
        {"type":"payment_intent.succeeded","livemode":false,"id":"evt_held",
         "data":{"object":{"id":"pi_held","status":"succeeded","amount_received":10000,
         "currency":"usd","metadata":{"attemptId":"%s"}}}}
        """
            .formatted(payment);
    var r =
        request(app, "/webhooks/payments/stripe")
            .header("Content-Type", "application/json")
            .header(
                "Stripe-Signature",
                Webhook.Signature.generateSignatureHeader(
                    event, SECRET, Instant.now().getEpochSecond()))
            .POST(HttpRequest.BodyPublishers.ofString(event));
    assertThat(client.send(r.build(), HttpResponse.BodyHandlers.ofString()).statusCode())
        .isEqualTo(204);
  }
}
