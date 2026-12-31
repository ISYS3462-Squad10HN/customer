package io.roomscanner.customer.commerce;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.stripe.net.Webhook;
import com.sun.net.httpserver.HttpServer;
import io.roomscanner.customer.commerce.adapters.out.CommerceOutboxKafkaAdapter;
import io.roomscanner.customer.commerce.application.BookingOutcomeService;
import io.roomscanner.customer.commerce.application.BookingPaymentService;
import io.roomscanner.customer.commerce.application.FixtureOwnerService;
import io.roomscanner.customer.commerce.application.PartnerFixtureRelay;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@org.springframework.test.annotation.DirtiesContext(
    classMode = org.springframework.test.annotation.DirtiesContext.ClassMode.AFTER_CLASS)
@ActiveProfiles("commerce-demo")
class CommerceJourneyTest extends CommerceDatabaseTest {
  // The HTTP journey runs without Redis; the cache adapter has its own tests.
  @org.springframework.test.context.bean.override.mockito.MockitoBean
  io.roomscanner.customer.commerce.application.ReplyCache replyCache;

  private static final String SECRET = UUID.randomUUID().toString();
  private static final String GATEWAY_KEY = UUID.randomUUID().toString();
  private static final JsonMapper JSON = new JsonMapper();
  private static final UUID ROOM = UUID.randomUUID();
  private static HttpServer catalogue;
  private final HttpClient browser = HttpClient.newHttpClient();
  private final List<String> sent = new ArrayList<>();

  /** Identities the gateway forwards after verifying an Identity session (X-Customer-Id). */
  private static final Map<String, String> CUSTOMERS =
      Map.of(
          "a", "019af234-5100-7000-8d00-00000000000a",
          "b", "019af234-5100-7000-8d00-00000000000b");

  private String customer = "";
  private CommerceOutboxKafkaAdapter relay;
  @LocalServerPort int port;
  @Autowired FixtureOwnerService owner;
  @Autowired BookingOutcomeService outcomes;
  @Autowired BookingPaymentService payments;
  @Autowired PartnerFixtureRelay partner;

  @DynamicPropertySource
  static void configure(DynamicPropertyRegistry properties) throws IOException {
    catalogue = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    catalogue.createContext(
        "/providers/",
        exchange -> {
          var response =
              JSON.writeValueAsBytes(
                  Map.of(
                      "providerId",
                      exchange.getRequestURI().getPath().split("/")[2],
                      "providerName",
                      "Demo hotel",
                      "rooms",
                      List.of(
                          Map.of(
                              "roomId",
                              ROOM,
                              "roomName",
                              "Twin",
                              "pricePerNight",
                              50,
                              "stockBasis",
                              "STAY_AVAILABILITY",
                              "availableQuantity",
                              2))));
          exchange.sendResponseHeaders(200, response.length);
          try (var out = exchange.getResponseBody()) {
            out.write(response);
          }
        });
    catalogue.start();
    properties.add(
        "commerce.catalogue", () -> "http://127.0.0.1:" + catalogue.getAddress().getPort());
    properties.add("commerce.webhook.secret", () -> SECRET);
    properties.add("commerce.stripe.secret-key", () -> "");
    properties.add("commerce.stripe.publishable-key", () -> "");
    properties.add("GATEWAY_COMMERCE_SECRET", () -> GATEWAY_KEY);
    properties.add(
        "spring.datasource.url",
        () -> "jdbc:postgresql://127.0.0.1:" + POSTGRES.getPort() + "/postgres");
    properties.add("spring.datasource.username", () -> "postgres");
    properties.add("commerce.relay.enabled", () -> "false");
  }

  @AfterAll
  static void close() {
    catalogue.stop(0);
  }

  @BeforeEach
  @SuppressWarnings("unchecked")
  void wireBroker() {
    KafkaTemplate<String, String> kafka = mock(KafkaTemplate.class);
    when(kafka.send(anyString(), anyString(), anyString()))
        .thenAnswer(
            call -> {
              sent.add(call.getArgument(2, String.class));
              return CompletableFuture.completedFuture(null);
            });
    relay = new CommerceOutboxKafkaAdapter(jdbc, kafka, owner, outcomes, partner, false, false);
  }

  void deliver() throws Exception {
    relay.publish();
    for (var id : sent) {
      relay.receive(id);
      relay.receive(id);
    }
    sent.clear();
  }

  JsonNode call(String path, Object body, int status, String... headers) throws Exception {
    var builder =
        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
            .timeout(Duration.ofSeconds(10));
    if (!path.startsWith("/webhooks/")) builder.header("X-Commerce-Gateway", GATEWAY_KEY);
    if (!customer.isBlank()) builder.header("X-Customer-Id", customer);
    if (headers.length > 0) builder.headers(headers);
    if (body != null)
      builder
          .header("Content-Type", "application/json")
          .POST(
              HttpRequest.BodyPublishers.ofString(
                  body instanceof String s ? s : JSON.writeValueAsString(body)));
    var pending = browser.sendAsync(builder.build(), HttpResponse.BodyHandlers.ofString());
    if (path.startsWith("/demo/partner") && body != null) {
      while (!pending.isDone()) {
        deliver();
        Thread.sleep(10);
      }
    }
    var response = pending.get();
    assertThat(response.statusCode()).as("%s %s", path, response.body()).isEqualTo(status);
    return response.body().isEmpty() ? null : JSON.readTree(response.body());
  }

  JsonNode post(String path, Object body, int status) throws Exception {
    return call(path, body, status, "Idempotency-Key", UUID.randomUUID().toString());
  }

  void login(String account) {
    customer = CUSTOMERS.getOrDefault(account, "");
  }

  private Map<String, Object> partnerStay() {
    var data = stay();
    data.put("providerId", "10b585c2-146d-4be1-aefb-bffe77ba0749");
    data.put("roomId", "8cc667ad-ddec-470a-98b5-a21a8eac2994");
    data.put("cityCode", "VN-HAN");
    return data;
  }

  private Map<String, Object> event(JsonNode order, String action) {
    return Map.of(
        "action",
        action,
        "version",
        order.get("fundsVersion").asLong(),
        "quoteId",
        order.get("quoteId").asString(),
        "paymentSessionId",
        order.get("paymentSessionId").asString());
  }

  @Test
  void partnerOwnsPaymentAndRefundAcrossUncertainDelivery() throws Exception {
    login("a");
    var path = "/demo/partner";
    var stay = partnerStay();
    var key = UUID.randomUUID().toString();
    assertThat(call(path + "/link", null, 200).get("mode").asString()).isEqualTo("SIMULATED");
    var quote = call(path, Map.of("stay", stay), 200, "Idempotency-Key", key);
    assertThat(call(path, Map.of("stay", stay), 200, "Idempotency-Key", key)).isEqualTo(quote);
    assertThat(
            jdbc.queryForList(
                """
        select o.kind from commerce_outbox o join commerce_inbox i
        on i.source='local' and i.event_id=o.id::text order by o.id""",
                String.class))
        .containsExactly("PMS_QUOTE", "PMS_REPLY");
    var changed = new HashMap<>(stay);
    changed.put("adults", 1);
    call(path, Map.of("stay", changed), 409, "Idempotency-Key", key);
    assertThat(quote.get("amountMinor").asLong()).isEqualTo(11000);
    var id = quote.get("orderId").asString();
    var url = path + "/" + id;
    var lost = event(quote, "LOST_REPLY");
    var paid = call(url, lost, 200, "Idempotency-Key", key);
    assertThat(paid.get("status").asString()).isEqualTo("OUTCOME_UNKNOWN");
    assertThat(call(url, lost, 200, "Idempotency-Key", key)).isEqualTo(paid);
    post(path, Map.of("stay", stay, "replacesOrderId", id), 409);
    post(url, event(quote, "OWNER_PAID"), 409);
    var held = post(url, event(paid, "CREATE_RESOLVED"), 200);
    var confirmed = post(url, event(held, "BOOKING_CONFIRMED"), 200);
    assertThat(confirmed.get("bookingId")).isEqualTo(held.get("bookingId"));
    var cancelled = post(url, event(confirmed, "CANCEL"), 200);
    assertThat(cancelled.get("paymentStatus").asString()).isEqualTo("REFUND_PENDING");
    var refunded = post(url, event(cancelled, "REFUNDED"), 200);
    assertThat(refunded.get("paymentStatus").asString()).isEqualTo("REFUNDED");
    post(url, event(cancelled, "REFUND_FAILED"), 409);
    var failed = post(url, event(refunded, "REFUND_FAILED"), 200);
    assertThat(failed.get("status").asString()).isEqualTo("CANCELLED");
    assertThat(jdbc.queryForList("select kind from commerce_outbox", String.class))
        .contains("PMS_CREATE", "PMS_CANCEL", "PMS_OUTCOME", "PMS_PAYMENT");
    assertThat(call(url, lost, 200, "Idempotency-Key", key)).isEqualTo(failed);
    assertThat(call(path, null, 200).get(0)).isEqualTo(failed);
    assertThat(jdbc.queryForObject("select count(*) from commerce_payment", Integer.class))
        .isZero();
    assertThat(jdbc.queryForObject("select count(*) from commerce_settlement", Integer.class))
        .isZero();
    login("b");
    call(url, null, 404);
    post(url, event(failed, "CANCEL"), 404);
    assertThat(call(path, null, 200).size()).isZero();
  }

  @Test
  void pendingPartnerRequestCanResumeAfterTheCallerIsGone() throws Exception {
    login("a");
    var key = UUID.randomUUID().toString();
    var request = Map.of("stay", partnerStay());
    var response =
        browser.send(
            HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/demo/partner"))
                .timeout(Duration.ofSeconds(20))
                .header("X-Commerce-Gateway", GATEWAY_KEY)
                .header("X-Customer-Id", customer)
                .header("Idempotency-Key", key)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(request)))
                .build(),
            HttpResponse.BodyHandlers.ofString());
    assertThat(response.statusCode()).isEqualTo(503);
    assertThat(JSON.readTree(response.body()).get("code").asString()).isEqualTo("PARTNER_PENDING");
    assertThat(jdbc.queryForObject("select count(*) from commerce_demo_partner", Integer.class))
        .isZero();
    deliver();
    var original = jdbc.queryForObject("select id from commerce_demo_partner", UUID.class);
    // Lose the receipt after the owner has committed. Redelivery must find the same order and
    // reply.
    jdbc.update("delete from commerce_inbox where source='local'");
    wireBroker();
    relay.receive(
        jdbc.queryForObject(
            "select id::text from commerce_outbox where kind='PMS_QUOTE'", String.class));
    deliver();
    var recovered = call("/demo/partner", request, 200, "Idempotency-Key", key);
    assertThat(recovered.get("orderId").asString()).isEqualTo(original.toString());
    assertThat(jdbc.queryForObject("select count(*) from commerce_demo_partner", Integer.class))
        .isOne();
    assertThat(jdbc.queryForObject("select count(*) from commerce_outbox", Integer.class))
        .isEqualTo(2);
  }

  @Test
  void onlyOneReplacementCanBePaid() throws Exception {
    login("a");
    String path = "/demo/partner";
    var stay = partnerStay();
    var first = post(path, Map.of("stay", stay), 200);
    String id = first.get("orderId").asString();
    var next = post(path, Map.of("stay", stay, "replacesOrderId", id), 200);
    post(path, Map.of("stay", stay, "replacesOrderId", id), 409);
    post(path + "/" + id, event(first, "OWNER_PAID"), 409);
    var url = path + "/" + next.get("orderId").asString();
    post(url, event(first, "OWNER_PAID"), 409);
    var saved = post(url, event(next, "OWNER_PAID"), 200);
    assertThat(saved.get("status").asString()).isEqualTo("PENDING_APPROVAL");
    post(url, event(saved, "CREATE_RESOLVED"), 409);
    var expired = post(path, Map.of("stay", stay), 200);
    jdbc.update("update commerce_demo_partner set expires_at=now()");
    post(path + "/" + expired.get("orderId").asString(), event(expired, "OWNER_PAID"), 409);
    stay.put("cityCode", "JP-TYO");
    post(path, Map.of("stay", stay), 400);
  }

  Map<String, Object> stay() {
    var start = LocalDate.now(ZoneOffset.UTC).plusDays(8);
    return new HashMap<>(
        Map.of(
            "providerId",
            UUID.randomUUID(),
            "roomId",
            ROOM,
            "cityCode",
            "JP-TYO",
            "checkInDate",
            start.toString(),
            "checkOutDate",
            start.plusDays(2).toString(),
            "adults",
            2,
            "children",
            0,
            "roomQuantity",
            1));
  }

  JsonNode book(String token, int status) throws Exception {
    var request = stay();
    var quote = post("/booking-quotes", request, 200);
    request.put("acceptedQuoteId", quote.get("quoteId").asString());
    request.put("paymentMethodToken", token);
    return post("/bookings", request, status);
  }

  @Test
  void verifiedCaptureSurvivesBrokerReplayAndRefundsOnce() throws Exception {
    login("a");
    var request = stay();
    var q = post("/booking-quotes", request, 200);
    var handle = q.get("quoteId").asString();
    assertThat(UUID.fromString(handle).version()).isEqualTo(7);
    request.put("acceptedQuoteId", handle);
    request.put("paymentMethodToken", "demo_success");
    var key = UUID.randomUUID().toString();
    var order = call("/bookings", request, 202, "Idempotency-Key", key);
    String id = order.get("bookingId").asString();
    assertThat(call("/bookings/" + id, null, 200).get("providerName").asString())
        .isEqualTo("Demo hotel");
    String payment = order.get("paymentId").asString();
    assertThat(call("/bookings", request, 202, "Idempotency-Key", key)).isEqualTo(order);
    assertThat(call("/demo/recover?quoteId=" + handle, null, 200)).isEqualTo(order);
    var recovery = call("/bookings/recovery?quoteId=" + handle, null, 200);
    assertThat(recovery.size()).isEqualTo(2);
    assertThat(recovery.get("bookingId").asString()).isEqualTo(id);
    assertThat(recovery.get("paymentStatus").asString()).isEqualTo("CAPTURED");
    assertThat(call("/bookings/" + id, null, 200).get("status").asString())
        .isEqualTo("RECONCILING_DISPATCH");
    deliver();
    deliver();
    assertThat(call("/bookings/" + id, null, 200).get("status").asString())
        .isEqualTo("PENDING_APPROVAL");
    assertThat(call("/bookings?group=PENDING_AND_ACTIVE", null, 200).get("items").size())
        .isEqualTo(1);
    var endpoint = "/demo/bookings/" + id + "/outcome";
    post(endpoint, Map.of("outcome", "CONFIRMED"), 204);
    post(endpoint, Map.of("outcome", "CONFIRMED"), 204);
    deliver();
    assertThat(call("/payments/" + payment, null, 200).get("status").asString())
        .isEqualTo("RELEASED");
    post("/bookings/" + id + "/cancellation-requests", Map.of("reason", "Changed dates"), 202);
    deliver();
    deliver();
    deliver();
    assertThat(call("/payments/" + payment, null, 200).get("status").asString())
        .isEqualTo("REFUNDED");
    assertThat(jdbc.queryForList("select operation from commerce_demo_processor", String.class))
        .containsExactlyInAnyOrder("AUTHORIZE", "CAPTURE", "RELEASE", "REFUND", "REVERSAL");
    assertThat(jdbc.queryForObject("select count(*) from commerce_demo_owner", Integer.class))
        .isEqualTo(1);
    login("b");
    call("/bookings/" + id, null, 404);
    call("/payments/" + payment, null, 404);
    post("/demo/payments/" + payment + "/confirm", Map.of("purpose", "BOOKING"), 404);
    post(endpoint, Map.of("outcome", "CONFIRMED"), 404);
    call("/demo/recover?quoteId=" + handle, null, 404);
    call("/bookings/recovery?quoteId=" + handle, null, 404);
  }

  @Test
  void declinedBookingRetryRecoversOnePaidStayWithoutChangingOwnerOrder() throws Exception {
    login("a");
    var request = stay();
    var quote = post("/booking-quotes", request, 200);
    var handle = quote.get("quoteId").asString();
    var quoteId = UUID.fromString(handle);
    var ownerOrder =
        jdbc.queryForObject("select order_id from commerce_quote where id=?", UUID.class, quoteId);

    request.put("acceptedQuoteId", handle);
    request.put("paymentMethodToken", "demo_decline");
    var failedKey = UUID.randomUUID().toString();
    call("/bookings", request, 402, "Idempotency-Key", failedKey);
    call("/bookings", request, 402, "Idempotency-Key", failedKey);
    var declined = call("/bookings/recovery?quoteId=" + handle, null, 200);
    assertThat(declined.get("paymentStatus").asString()).isEqualTo("FAILED");
    assertThat(declined.get("bookingId").asString()).isEqualTo(ownerOrder.toString());
    assertThat(call("/bookings?group=PENDING_AND_ACTIVE", null, 200).get("items").size()).isZero();
    var first =
        jdbc.queryForMap(
            "select id,provider_reference,processor_account,currency,amount_minor from"
                + " commerce_payment where status='FAILED'");
    assertThat(jdbc.queryForObject("select count(*) from commerce_payment", Integer.class)).isOne();

    request.put("paymentMethodToken", "demo_success");
    var paidKey = UUID.randomUUID().toString();
    var paid = call("/bookings", request, 202, "Idempotency-Key", paidKey);
    assertThat(paid.get("paymentId").asString()).isNotEqualTo(first.get("id").toString());
    assertThat(call("/bookings", request, 202, "Idempotency-Key", paidKey)).isEqualTo(paid);
    assertThat(call("/demo/recover?quoteId=" + handle, null, 200)).isEqualTo(paid);
    assertThat(
            jdbc.queryForList(
                "select distinct q.order_id from commerce_booking b join commerce_quote q on"
                    + " b.quote_id=q.id",
                UUID.class))
        .containsExactly(ownerOrder);

    // A signed but stale event for the failed attempt must not revive it, create another stay,
    // or update the current payment. This is a synthetic fixture, not a real Stripe transaction.
    var stale =
        JSON.writeValueAsString(
            Map.of(
                "type",
                "payment_intent.succeeded",
                "id",
                "evt_declined_late",
                "account",
                first.get("processor_account"),
                "livemode",
                false,
                "data",
                Map.of(
                    "object",
                    Map.of(
                        "id", first.get("provider_reference"),
                        "status", "succeeded",
                        "amount_received", first.get("amount_minor"),
                        "currency", first.get("currency"),
                        "metadata", Map.of("attemptId", first.get("id").toString())))));
    call(
        "/webhooks/payments/stripe",
        stale,
        204,
        "Stripe-Signature",
        Webhook.Signature.generateSignatureHeader(stale, SECRET, Instant.now().getEpochSecond()));
    deliver();
    deliver();
    var trips = call("/bookings?group=PENDING_AND_ACTIVE", null, 200).get("items");
    assertThat(trips.size()).isOne();
    assertThat(trips.get(0).get("bookingId").asString())
        .isEqualTo(paid.get("bookingId").asString());
    var recovered = call("/demo/recover?quoteId=" + handle, null, 200);
    assertThat(recovered.get("bookingId")).isEqualTo(paid.get("bookingId"));
    assertThat(recovered.get("paymentId")).isEqualTo(paid.get("paymentId"));
    assertThat(
            jdbc.queryForObject(
                "select status from commerce_payment where id=?", String.class, first.get("id")))
        .isEqualTo("FAILED");
    assertThat(
            jdbc.queryForObject(
                "select count(*) from commerce_outbox where kind='BOOKING_CREATE'", Integer.class))
        .isOne();
  }

  @Test
  void replacementAfterDefiniteDeclineKeepsIntentAndDispatchesOnlyTheReplacementOrder()
      throws Exception {
    login("a");
    var request = stay();
    String original = post("/booking-quotes", request, 200).get("quoteId").asString();
    UUID originalId = UUID.fromString(original);
    UUID intent =
        jdbc.queryForObject(
            "select intent_id from commerce_quote where id=?", UUID.class, originalId);
    UUID firstOwnerOrder =
        jdbc.queryForObject(
            "select order_id from commerce_quote where id=?", UUID.class, originalId);
    request.put("acceptedQuoteId", original);
    request.put("paymentMethodToken", "demo_decline");
    call("/bookings", request, 402, "Idempotency-Key", UUID.randomUUID().toString());
    var failed = call("/bookings/recovery?quoteId=" + original, null, 200);
    assertThat(failed.get("paymentStatus").asString()).isEqualTo("FAILED");
    var failedDetail = call("/bookings/" + failed.get("bookingId").asString(), null, 200);
    assertThat(failedDetail.get("paymentStatus").asString()).isEqualTo("FAILED");
    assertThat(failedDetail.get("paymentId").isString()).isTrue();
    UUID failedPayment = UUID.fromString(failedDetail.get("paymentId").asString());
    assertThat(
            jdbc.queryForObject(
                "select count(*) from commerce_outbox where kind='BOOKING_CREATE'", Integer.class))
        .isZero();

    var refresh = new HashMap<>(request);
    refresh.remove("acceptedQuoteId");
    refresh.remove("paymentMethodToken");
    refresh.put("refreshOf", original);
    String replacement =
        call(
                "/booking-quotes",
                refresh,
                200,
                "Idempotency-Key",
                UUID.randomUUID().toString(),
                "X-Demo-Reprice",
                "true")
            .get("quoteId")
            .asString();
    UUID replacementId = UUID.fromString(replacement);
    assertThat(replacementId).isNotEqualTo(originalId);
    assertThat(
            jdbc.queryForObject(
                "select intent_id from commerce_quote where id=?", UUID.class, replacementId))
        .isEqualTo(intent);
    UUID replacementOwnerOrder =
        jdbc.queryForObject(
            "select order_id from commerce_quote where id=?", UUID.class, replacementId);
    // Record the existing implementation: a replacement quote has a new owner-facing order ID.
    // Nam confirmed the rule is consistent with the pinned contract; paired acceptance remains
    // open.
    assertThat(replacementOwnerOrder).isNotEqualTo(firstOwnerOrder);
    assertThat(
            jdbc.queryForObject(
                "select amount_minor from commerce_quote where id=?", Long.class, replacementId))
        .isGreaterThan(
            jdbc.queryForObject(
                "select amount_minor from commerce_quote where id=?", Long.class, originalId));
    assertThat(
            jdbc.queryForObject(
                "select count(*) from commerce_outbox where kind='BOOKING_CREATE'", Integer.class))
        .isZero();

    request.put("acceptedQuoteId", replacement);
    request.put("paymentMethodToken", "demo_success");
    String key = UUID.randomUUID().toString();
    var paid = call("/bookings", request, 202, "Idempotency-Key", key);
    assertThat(paid.get("bookingId")).isNotEqualTo(failed.get("bookingId"));
    UUID paidPayment = UUID.fromString(paid.get("paymentId").asString());
    assertThat(paidPayment).isNotEqualTo(failedPayment);
    assertThat(call("/bookings", request, 202, "Idempotency-Key", key)).isEqualTo(paid);
    deliver();
    deliver();
    assertThat(
            jdbc.queryForObject(
                "select count(*) from commerce_outbox where kind='BOOKING_CREATE'", Integer.class))
        .isOne();
    assertThat(
            jdbc.queryForObject(
                "select q.order_id from commerce_booking b join commerce_quote q on b.quote_id=q.id where b.id=?",
                UUID.class,
                UUID.fromString(paid.get("bookingId").asString())))
        .isEqualTo(replacementOwnerOrder);
    var create =
        JSON.readTree(
            jdbc.queryForObject(
                "select payload::text from commerce_outbox where kind='BOOKING_CREATE'",
                String.class));
    assertThat(create.get("orderId").asString()).isEqualTo(replacementOwnerOrder.toString());
    assertThat(create.get("payment").get("paymentId").asString()).isEqualTo(paidPayment.toString());
    assertThat(create.get("payment").get("status").asString()).isEqualTo("CAPTURED");
    UUID paidBooking = UUID.fromString(paid.get("bookingId").asString());
    assertThat(jdbc.queryForObject("select count(*) from commerce_demo_owner", Integer.class))
        .isOne();
    assertThat(
            jdbc.queryForObject(
                "select status from commerce_demo_owner where booking_id=?",
                String.class,
                paidBooking))
        .isEqualTo("PENDING_APPROVAL");
    var trips = call("/bookings?group=PENDING_AND_ACTIVE", null, 200).get("items");
    assertThat(trips.size()).isOne();
    assertThat(trips.get(0).get("bookingId")).isEqualTo(paid.get("bookingId"));
    assertThat(trips.get(0).get("status").asString()).isEqualTo("PENDING_APPROVAL");
  }

  @Test
  void declinedPremiumCanRetryWithoutActivatingOrCapturingTheFirstAttempt() throws Exception {
    login("a");
    var path = "/memberships/premium/checkout";
    var request = Map.of("returnPath", "/account/premium");
    String first = post(path, request, 201).get("paymentId").asString();
    String decline = "/demo/payments/" + first + "/decline";
    login("b");
    post(decline, Map.of(), 404);
    login("a");
    post(decline, Map.of(), 204);
    post(decline, Map.of(), 204);
    post("/demo/payments/" + first + "/confirm", Map.of("purpose", "PREMIUM"), 409);
    assertThat(call("/memberships/me", null, 200).get("tier").asString()).isEqualTo("STANDARD");
    assertThat(call("/payments/" + first, null, 200).get("demoAuthorization").asString())
        .isEqualTo("DECLINED");
    assertThat(jdbc.queryForList("select operation from commerce_demo_processor", String.class))
        .containsExactly("AUTHORIZE");
    String next = post(path, request, 201).get("paymentId").asString();
    assertThat(next).isNotEqualTo(first);
    post("/demo/payments/" + next + "/confirm", Map.of("purpose", "PREMIUM"), 204);
    post("/demo/payments/" + next + "/decline", Map.of(), 409);
    assertThat(call("/memberships/me", null, 200).get("tier").asString()).isEqualTo("PREMIUM");
  }

  @Test
  void directAccountWebhookRecoversOnlyTheVerifiedOriginalCharge() throws Exception {
    login("a");
    var payment = book("demo_lost", 202).get("paymentId").asString();
    var event =
        """
        {"type":"payment_intent.succeeded","livemode":false,"id":"evt_direct",
         "data":{"object":{"id":"pi_%1$s","status":"succeeded","amount_received":10000,
         "currency":"usd","metadata":{"attemptId":"%1$s"}}}}
        """
            .formatted(payment);
    var path = "/webhooks/payments/stripe";
    var unrelated = event.replace("pi_" + payment, "pi_unrelated");
    call(
        path,
        unrelated,
        503,
        "Stripe-Signature",
        Webhook.Signature.generateSignatureHeader(
            unrelated, SECRET, Instant.now().getEpochSecond()));
    assertThat(call("/payments/" + payment, null, 200).get("status").asString())
        .isEqualTo("PROCESSING");
    for (int delivery = 0; delivery < 2; delivery++) {
      call(
          path,
          event,
          204,
          "Stripe-Signature",
          Webhook.Signature.generateSignatureHeader(event, SECRET, Instant.now().getEpochSecond()));
    }
    assertThat(call("/payments/" + payment, null, 200).get("status").asString())
        .isEqualTo("CAPTURED");
    assertThat(jdbc.queryForList("select kind from commerce_outbox", String.class))
        .containsExactly("BOOKING_CREATE");
  }

  @Test
  void lostReplyCanBeReconciledWithoutTheBrowserOrWebhook() throws Exception {
    login("a");
    var order = book("demo_lost", 202);
    var payment = order.get("paymentId").asString();
    jdbc.update("update commerce_payment set capture_started_at=now()-interval '25 hours'");
    payments.reconcileStale();
    payments.reconcileStale();
    assertThat(call("/payments/" + payment, null, 200).get("status").asString())
        .isEqualTo("CAPTURED");
    assertThat(
            jdbc.queryForObject(
                "select count(*) from commerce_demo_processor where operation='CAPTURE'",
                Integer.class))
        .isOne();
    assertThat(
            jdbc.queryForObject(
                "select count(*) from commerce_outbox where kind='BOOKING_CREATE'", Integer.class))
        .isOne();
  }

  @Test
  void pendingCaptureAndPremiumRequireVerifiedEvents() throws Exception {
    login("a");
    var order = book("demo_lost", 202);
    String pay = order.get("paymentId").asString();
    assertThat(order.get("paymentStatus").asString()).isEqualTo("PROCESSING");
    assertThat(jdbc.queryForObject("select count(*) from commerce_outbox", Integer.class)).isZero();
    post("/demo/payments/" + pay + "/confirm", Map.of("purpose", "BOOKING"), 204);
    post("/demo/payments/" + pay + "/confirm", Map.of("purpose", "BOOKING"), 204);
    assertThat(
            jdbc.queryForObject(
                "select count(*) from commerce_outbox where kind='BOOKING_CREATE'", Integer.class))
        .isOne();
    deliver();
    deliver();
    post(
        "/demo/bookings/" + order.get("bookingId").asString() + "/outcome",
        Map.of("outcome", "REJECTED"),
        204);
    deliver();
    assertThat(call("/payments/" + pay, null, 200).get("status").asString()).isEqualTo("REFUNDED");
    var membership =
        post("/memberships/premium/checkout", Map.of("returnPath", "/account/premium"), 201);
    String premium = membership.get("paymentId").asString();
    assertThat(call("/memberships/me", null, 200).get("tier").asString()).isEqualTo("STANDARD");
    post("/demo/payments/" + premium + "/confirm", Map.of("purpose", "PREMIUM"), 204);
    var active = call("/memberships/me", null, 200);
    assertThat(active.get("tier").asString()).isEqualTo("PREMIUM");
    post("/demo/payments/" + premium + "/confirm", Map.of("purpose", "PREMIUM"), 204);
    assertThat(call("/memberships/me", null, 200)).isEqualTo(active);
    assertThat(jdbc.queryForObject("select count(*) from commerce_booking", Integer.class)).isOne();
  }

  @Test
  void premiumWebhookRetriesTheSameEventWhenCaptureTimeWasUnavailable() throws Exception {
    login("a");
    var checkout =
        post("/memberships/premium/checkout", Map.of("returnPath", "/account/premium"), 201);
    var id = checkout.get("paymentId").asString();
    var event =
        """
        {"type":"payment_intent.succeeded","livemode":false,"account":"acct_roomscanner_fixture",
         "id":"evt_%1$s","data":{"object":{"id":"pi_%1$s","status":"succeeded","amount_received":10000,
         "currency":"usd","metadata":{"attemptId":"%1$s"}}}}
        """
            .formatted(id);
    call(
        "/webhooks/payments/stripe",
        event,
        503,
        "Stripe-Signature",
        Webhook.Signature.generateSignatureHeader(event, SECRET, Instant.now().getEpochSecond()));
    assertThat(
            jdbc.queryForObject(
                "select count(*) from commerce_inbox where source='stripe'", Integer.class))
        .isZero();
    assertThat(call("/memberships/me", null, 200).get("tier").asString()).isEqualTo("STANDARD");
    // Fixture confirmation records the processor time and redelivers evt_<paymentId>.
    post("/demo/payments/" + id + "/confirm", Map.of("purpose", "PREMIUM"), 204);
    call(
        "/webhooks/payments/stripe",
        event,
        204,
        "Stripe-Signature",
        Webhook.Signature.generateSignatureHeader(event, SECRET, Instant.now().getEpochSecond()));
    assertThat(call("/memberships/me", null, 200).get("tier").asString()).isEqualTo("PREMIUM");
    assertThat(jdbc.queryForList("select kind from commerce_outbox", String.class))
        .containsExactly("MEMBERSHIP_ACTIVATED");
  }

  @Test
  void fixtureCannotManufactureAnUnsentOrDeclinedBookingCapture() throws Exception {
    login("a");
    var id = UUID.fromString(book("demo_pending", 202).get("paymentId").asString());
    var confirm = "/demo/payments/" + id + "/confirm";
    post(confirm, Map.of("purpose", "PREMIUM"), 409);
    assertThat(call("/payments/" + id, null, 200).get("status").asString()).isEqualTo("PROCESSING");
    jdbc.update("update commerce_demo_processor set state='DECLINED' where id=?", id);
    post(confirm, Map.of("purpose", "BOOKING"), 409);
    jdbc.update("delete from commerce_demo_processor where id=?", id);
    post(confirm, Map.of("purpose", "BOOKING"), 409);
    assertThat(call("/payments/" + id, null, 200).get("status").asString()).isEqualTo("PROCESSING");
    assertThat(jdbc.queryForObject("select count(*) from commerce_demo_processor", Integer.class))
        .isZero();
    assertThat(
            jdbc.queryForObject(
                "select count(*) from commerce_outbox where kind='BOOKING_CREATE'", Integer.class))
        .isZero();
  }

  @Test
  void untrustedAndMismatchedWebhooksCannotAdvancePayment() throws Exception {
    login("a");
    var payment = book("demo_pending", 202).get("paymentId").asString();
    var path = "/webhooks/payments/stripe";
    call(path, "{}", 401, "Stripe-Signature", "bad");
    call(
        path,
        "{",
        400,
        "Stripe-Signature",
        Webhook.Signature.generateSignatureHeader("{", SECRET, Instant.now().getEpochSecond()));
    var event =
        JSON.writeValueAsString(
            Map.of(
                "type",
                "payment_intent.succeeded",
                "id",
                "evt_1",
                "account",
                "wrong",
                "livemode",
                false,
                "data",
                Map.of(
                    "object",
                    Map.of(
                        "id",
                        "pi_" + payment,
                        "status",
                        "succeeded",
                        "amount_received",
                        10000,
                        "currency",
                        "usd",
                        "metadata",
                        Map.of("attemptId", payment)))));
    call(
        path,
        event,
        409,
        "Stripe-Signature",
        Webhook.Signature.generateSignatureHeader(event, SECRET, Instant.now().getEpochSecond()));
    assertThat(call("/payments/" + payment, null, 200).get("status").asString())
        .isEqualTo("PROCESSING");
    post("/demo/payments/" + payment + "/confirm", Map.of("purpose", "BOOKING"), 204);
    var corrected = event.replace("wrong", "acct_roomscanner_fixture");
    for (var payload : List.of(corrected, corrected, corrected.replace("evt_1", "evt_2"))) {
      call(
          path,
          payload,
          204,
          "Stripe-Signature",
          Webhook.Signature.generateSignatureHeader(
              payload, SECRET, Instant.now().getEpochSecond()));
    }
    assertThat(
            jdbc.queryForObject(
                "select count(*) from commerce_outbox where kind='BOOKING_CREATE'", Integer.class))
        .isOne();
  }

  @Test
  void refusesDirectCustomerClaimsWithoutTheGatewayCredential() throws Exception {
    var request =
        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/memberships/me"))
            .timeout(Duration.ofSeconds(10))
            .header("X-Customer-Id", CUSTOMERS.get("a"));
    assertThat(browser.send(request.build(), HttpResponse.BodyHandlers.discarding()).statusCode())
        .isEqualTo(401);
    request.header("X-Commerce-Gateway", "forged");
    assertThat(browser.send(request.build(), HttpResponse.BodyHandlers.discarding()).statusCode())
        .isEqualTo(401);
    login("a");
    call("/memberships/me", null, 401, "X-Commerce-Gateway", GATEWAY_KEY);
  }

  @Test
  void sessionAndInputBoundariesFailClosed() throws Exception {
    call("/memberships/me", null, 401);
    call("/memberships/me", null, 401, "X-Customer-Id", "not-a-customer");
    // UUID.fromString also accepts short and upper-case spellings; the gateway sends only
    // canonical.
    call("/memberships/me", null, 401, "X-Customer-Id", "1-1-1-1-1");
    call("/memberships/me", null, 401, "X-Customer-Id", "019AF234-5100-7000-8D00-00000000000A");
    // The guest account switch is gone: no session can be opened inside Commerce.
    call("/demo/session", null, 401);
    post("/demo/session", Map.of("account", "a"), 401);
    login("a");
    // Two identities in one request are ambiguous; neither is trusted.
    call("/memberships/me", null, 401, "X-Customer-Id", "019af234-5100-7000-8d00-00000000000b");
    call("/memberships/me", null, 403, "Sec-Fetch-Site", "cross-site");
    call("/memberships/me", null, 200, "Sec-Fetch-Site", "same-origin");
    call("/booking-quotes", stay(), 400);
    post("/booking-quotes", Map.of(), 400);
    post("/bookings/bad/cancellation-requests", Map.of(), 400);
    post("/memberships/premium/checkout", Map.of(), 400);
    var declined = book("demo_decline", 402);
    assertThat(declined.get("code").asString()).isEqualTo("PAYMENT_DECLINED");
    // Default off: strict readers on the original contract must still accept the response.
    assertThat(declined.propertyNames()).containsExactlyInAnyOrder("code", "message", "traceId");
    assertThat(declined.get("message").asString())
        .isIn(
            java.util.Arrays.stream(
                    io.roomscanner.customer.commerce.application.DeclineReason.values())
                .map(io.roomscanner.customer.commerce.application.DeclineReason::message)
                .toList());
    login("signed-out");
    call("/bookings?group=PAST", null, 401);
  }
}
