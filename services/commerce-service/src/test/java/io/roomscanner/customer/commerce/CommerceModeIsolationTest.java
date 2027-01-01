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
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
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

  @Test
  void cutoverKeepsOriginalRecoveryAndVerifiesDisposableBackupRestore() throws Exception {
    try (var database =
        EmbeddedPostgres.builder().setServerConfig("listen_addresses", "127.0.0.1").start()) {
      var admin = new JdbcTemplate(database.getDatabase("postgres", "template1"));
      var db = new JdbcTemplate(database.getPostgresDatabase());
      var originalProcessor = stripe("acct_test");
      var existingMember = UUID.randomUUID();
      var heldCustomer = UUID.randomUUID();
      var capturedAt = Instant.now().truncatedTo(ChronoUnit.SECONDS);
      String existing;
      String held;
      try (var app = boot(database, "commerce", true, originalProcessor)) {
        existing = startPremium(app, existingMember);
        when(originalProcessor.capture(
                eq(UUID.fromString(existing)), any(), eq("USD"), eq(10000L), eq(1)))
            .thenReturn(
                new PaymentPort.Result("PENDING", "pi_existing", "acct_test", "USD", 10000L));
        when(originalProcessor.lookup(UUID.fromString(existing), "pi_existing"))
            .thenReturn(
                Optional.of(
                    new PaymentPort.Result(
                        "SUCCESS", "pi_existing", "acct_test", "USD", 10000L, capturedAt)));
        send(
            app,
            existingMember,
            "/payments/" + existing + "/card",
            Map.of("paymentMethodToken", "ctoken_existing"),
            200);
        deliver(app, existing, "evt_existing", "pi_existing");
        held = startPremium(app, heldCustomer);
        when(originalProcessor.capture(
                eq(UUID.fromString(held)), any(), eq("USD"), eq(10000L), eq(1)))
            .thenReturn(new PaymentPort.Result("PENDING", "pi_held", "acct_test", "USD", 10000L));
        send(
            app,
            heldCustomer,
            "/payments/" + held + "/card",
            Map.of("paymentMethodToken", "ctoken_held"),
            200);
      }

      // These names and sources are hard-coded disposable databases in the embedded cluster.
      // CREATE DATABASE TEMPLATE is a same-cluster copy rehearsal, not a portable pg_dump backup.
      var before = tableCounts(db);
      assertThat(before)
          .containsEntry("commerce_payment", 2L)
          .containsEntry("commerce_inbox", 1L)
          .containsEntry("commerce_outbox", 1L);
      admin.execute("create database cutover_backup template postgres");
      admin.execute("create database cutover_restored template cutover_backup");
      admin.execute("create database cutover_legacy template cutover_backup");
      admin.execute("create database cutover_clean");
      var backup = new JdbcTemplate(database.getDatabase("postgres", "cutover_backup"));
      var restored = new JdbcTemplate(database.getDatabase("postgres", "cutover_restored"));
      var legacy = new JdbcTemplate(database.getDatabase("postgres", "cutover_legacy"));
      assertThat(tableCounts(backup)).isEqualTo(before);
      assertThat(tableCounts(restored)).isEqualTo(before);
      assertThat(
              restored.queryForObject(
                  "select count(*) from commerce_payment where status='CAPTURED' and valid_until is not null",
                  Long.class))
          .isEqualTo(1L);
      assertThat(
              restored.queryForObject(
                  "select count(*) from commerce_payment where status='REQUIRES_ACTION' and capture_started_at is not null",
                  Long.class))
          .isEqualTo(1L);
      // Model the older schema on a test clone ONLY; never mutate the original or backup marker.
      legacy.execute("drop table commerce_database_identity");

      when(originalProcessor.lookup(UUID.fromString(held), "pi_held"))
          .thenReturn(
              Optional.of(
                  new PaymentPort.Result(
                      "SUCCESS", "pi_held", "acct_test", "USD", 10000L, capturedAt)));
      try (var original = boot(database, "commerce", false, originalProcessor)) {
        assertThat(
                send(original, existingMember, "/memberships/me", null, 200)
                    .path("tier")
                    .asString())
            .isEqualTo("PREMIUM");
        assertThat(
                send(original, heldCustomer, "/payments/" + held, null, 200)
                    .path("status")
                    .asString())
            .isEqualTo("REQUIRES_ACTION");
        send(
            original,
            UUID.randomUUID(),
            "/memberships/premium/checkout",
            Map.of("returnPath", "/account/premium"),
            503);
        assertThatThrownBy(
                () -> boot(database, "cutover_restored", "commerce", false, stripe("acct_wrong")))
            .hasStackTraceContaining("Commerce database mode or processor account does not match");
        assertThatThrownBy(
                () -> boot(database, "cutover_legacy", "commerce", false, stripe("acct_test")))
            .hasStackTraceContaining("Unmarked Commerce database contains existing records");
        assertThat(tableCounts(backup)).isEqualTo(before);
        assertThat(tableCounts(restored)).isEqualTo(before);
        assertThat(tableCounts(db)).isEqualTo(before);

        try (var clean =
            boot(database, "cutover_clean", "commerce", false, stripe("acct_candidate"))) {
          assertThat(
                  send(clean, existingMember, "/memberships/me", null, 200).path("tier").asString())
              .isEqualTo("STANDARD");
          send(clean, heldCustomer, "/payments/" + held, null, 404);
          send(
              clean,
              UUID.randomUUID(),
              "/memberships/premium/checkout",
              Map.of("returnPath", "/account/premium"),
              503);
          var cleanDb = new JdbcTemplate(database.getDatabase("postgres", "cutover_clean"));
          assertThat(tableCounts(cleanDb))
              .containsEntry("commerce_payment", 0L)
              .containsEntry("commerce_inbox", 0L)
              .containsEntry("commerce_outbox", 0L);
        }

        // Abort the candidate: only original receives the held event. Do not restore a stale
        // snapshot over the source or run recovery on two copies of the same obligations.
        deliver(original, held);
        deliver(original, held);
        assertThat(
                send(original, heldCustomer, "/memberships/me", null, 200).path("tier").asString())
            .isEqualTo("PREMIUM");
        assertThat(
                send(original, existingMember, "/memberships/me", null, 200)
                    .path("tier")
                    .asString())
            .isEqualTo("PREMIUM");
      }
      verify(originalProcessor, times(2)).capture(any(), any(), any(), anyLong(), anyInt());
      assertThat(tableCounts(db))
          .containsEntry("commerce_payment", 2L)
          .containsEntry("commerce_inbox", 2L)
          .containsEntry("commerce_outbox", 2L);
      assertThat(tableCounts(backup)).isEqualTo(before);
      assertThat(tableCounts(restored)).isEqualTo(before);
      System.out.println(
          "Cutover rehearsal: backup/restore counts match all Commerce tables; source payments=2, signed receipts=2, outbox=2, processor captures=2; candidate payments=0.");
    }
  }

  private Map<String, Long> tableCounts(JdbcTemplate db) {
    var counts = new java.util.TreeMap<String, Long>();
    for (var table :
        db.queryForList(
            "select tablename from pg_tables where schemaname='public' and left(tablename,9)='commerce_' order by tablename",
            String.class)) {
      // Synthetic repository-owned names only.
      if (!table.matches("commerce_[a-z_]+"))
        throw new IllegalStateException("Unexpected fixture table");
      counts.put(table, db.queryForObject("select count(*) from public." + table, Long.class));
    }
    return counts;
  }

  @ParameterizedTest
  @CsvSource({"JP-TYO,USD,11475,KRW", "KR-SEL,KRW,382200,USD"})
  void pendingRefundContinuesWhileCheckoutAdmissionIsClosed(
      String city, String currency, long amount, String otherCurrency) throws Exception {
    try (var database =
        EmbeddedPostgres.builder().setServerConfig("listen_addresses", "127.0.0.1").start()) {
      var db = new JdbcTemplate(database.getPostgresDatabase());
      var stripe = stripe("acct_test");
      var customer = UUID.randomUUID();
      var intent = UUID.randomUUID();
      var quote = UUID.randomUUID();
      var booking = UUID.randomUUID();
      var payment = UUID.randomUUID();
      var provider = UUID.randomUUID();
      var room = UUID.randomUUID();
      var action = UUID.randomUUID();
      var captured = Instant.now().minusSeconds(90000);
      try (var app = boot(database, "commerce", false, stripe)) {
        db.update(
            "insert into commerce_intent(id,customer_id,current_handle,booking_id) values(?,?,?,?)",
            intent,
            customer,
            quote,
            booking);
        db.update(
            """
            insert into commerce_quote(id,intent_id,customer_id,provider_id,room_id,city_code,
              check_in,check_out,room_quantity,adults,children,owner_quote_id,room_name,premium,
              repriced,currency,amount_minor,discount_amount_minor,expires_at,order_id)
            values(?,?,?,?,?,?,'2027-01-15','2027-01-18',1,2,0,'owner-1','room',
              false,false,?,?,0,now(),?)
            """,
            quote,
            intent,
            customer,
            provider,
            room,
            city,
            currency,
            amount,
            booking);
        db.update(
            """
            insert into commerce_booking(id,customer_id,payment_id,quote_id,provider_id,room_id,city_code,
              check_in,check_out,room_quantity,adults,children,room_name,currency,amount_minor,
              discount_amount_minor,status,provider_booking_id)
            values(?,?,?,?,?,?,?,'2027-01-15','2027-01-18',1,2,0,'room',?,?,0,
              'CANCELLED_BY_PROVIDER',?)
            """,
            booking,
            customer,
            payment,
            quote,
            provider,
            room,
            city,
            currency,
            amount,
            UUID.randomUUID());
        db.update(
            """
            insert into commerce_payment(id,customer_id,booking_id,purpose,status,currency,amount_minor,
              processor_account,provider_reference,captured_at)
            values(?,?,?,'BOOKING','REFUND_PENDING',?,?,'acct_test','pi_drain',?)
            """,
            payment,
            customer,
            booking,
            currency,
            amount,
            java.sql.Timestamp.from(captured));
        db.update(
            """
            insert into commerce_settlement(action_id,operation,payment_id,original_reference,status,pending_since)
            values(?,'REFUND',?,'pi_drain','PENDING',?)
            """,
            action,
            payment,
            java.sql.Timestamp.from(captured));
        var service =
            app.getBean(io.roomscanner.customer.commerce.application.SettlementService.class);
        when(stripe.lookupRefund(action, "pi_drain")).thenReturn(Optional.empty());
        service.reconcilePending();
        var flagged =
            db.queryForObject(
                "select flagged_at from commerce_settlement where action_id=?",
                java.sql.Timestamp.class,
                action);
        assertThat(flagged).isNotNull();
        send(
            app,
            customer,
            "/memberships/premium/checkout",
            Map.of("returnPath", "/account/premium"),
            503);

        // A success in a different currency or amount cannot resolve the stored refund.
        for (var mismatch :
            List.of(
                new PaymentPort.Result(
                    "SUCCESS", "re_wrong_currency", "acct_test", otherCurrency, amount),
                new PaymentPort.Result(
                    "SUCCESS", "re_wrong_amount", "acct_test", currency, amount - 1))) {
          when(stripe.lookupRefund(action, "pi_drain")).thenReturn(Optional.of(mismatch));
          service.reconcilePending();
          assertThat(
                  db.queryForMap(
                      "select status,currency,amount_minor,refunded_at from commerce_payment where id=?",
                      payment))
              .containsEntry("status", "REFUND_PENDING")
              .containsEntry("currency", currency)
              .containsEntry("amount_minor", amount)
              .containsEntry("refunded_at", null);
          assertThat(
                  db.queryForMap(
                      "select status,result_reference from commerce_settlement where action_id=?",
                      action))
              .containsEntry("status", "PENDING")
              .containsEntry("result_reference", null);
          assertThat(
                  db.queryForObject(
                      "select count(*) from commerce_outbox where kind='REFUND_COMPLETED' and aggregate_id=?",
                      Long.class,
                      booking))
              .isZero();
        }

        when(stripe.lookupRefund(action, "pi_drain"))
            .thenReturn(
                Optional.of(
                    new PaymentPort.Result("SUCCESS", "re_drain", "acct_test", currency, amount)));
        service.reconcilePending();
        service.reconcilePending();
        service.resume();
        var refunded =
            db.queryForMap(
                "select status,currency,amount_minor,refunded_at from commerce_payment where id=?",
                payment);
        assertThat(refunded)
            .containsEntry("status", "REFUNDED")
            .containsEntry("currency", currency)
            .containsEntry("amount_minor", amount);
        assertThat(refunded.get("refunded_at")).isNotNull();
        assertThat(
                db.queryForMap(
                    "select status,result_reference,flagged_at from commerce_settlement where action_id=?",
                    action))
            .containsEntry("status", "SUCCEEDED")
            .containsEntry("result_reference", "re_drain")
            .containsEntry("flagged_at", flagged);
        assertThat(
                db.queryForObject(
                    "select count(*) from commerce_outbox where kind='REFUND_COMPLETED' and aggregate_id=?",
                    Long.class,
                    booking))
            .isEqualTo(1L);
        verify(stripe, never()).settle(any(), any(), any(), any(), anyLong());
        verify(stripe, never()).capture(any(), any(), any(), anyLong(), anyInt());
      }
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
    return boot(database, "postgres", mode, accepting, stripe);
  }

  private ConfigurableApplicationContext boot(
      EmbeddedPostgres database,
      String databaseName,
      String mode,
      boolean accepting,
      StripePaymentAdapter stripe) {
    var builder = new SpringApplicationBuilder(CommerceServiceApplication.class).profiles(mode);
    if (stripe != null) {
      builder.initializers(
          context ->
              context.addBeanFactoryPostProcessor(
                  factory -> factory.registerSingleton("stripePaymentAdapter", stripe)));
    }
    return builder.run(
        "--server.port=0",
        "--spring.datasource.url=jdbc:postgresql://127.0.0.1:"
            + database.getPort()
            + "/"
            + databaseName,
        "--spring.datasource.username=postgres",
        "--commerce.webhook.secret=" + SECRET,
        "--GATEWAY_COMMERCE_SECRET=" + GATEWAY,
        "--commerce.stripe.secret-key=",
        "--commerce.stripe.publishable-key=pk_test_fixture",
        "--commerce.checkout.enabled=" + accepting,
        "--commerce.premium.checkout-origin=https://portal.example",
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
    deliver(app, payment, "evt_held", "pi_held");
  }

  private void deliver(
      ConfigurableApplicationContext app, String payment, String eventId, String reference)
      throws Exception {
    var event =
        """
        {"type":"payment_intent.succeeded","livemode":false,"id":"%s",
         "data":{"object":{"id":"%s","status":"succeeded","amount_received":10000,
         "currency":"usd","metadata":{"attemptId":"%s"}}}}
        """
            .formatted(eventId, reference, payment);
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
