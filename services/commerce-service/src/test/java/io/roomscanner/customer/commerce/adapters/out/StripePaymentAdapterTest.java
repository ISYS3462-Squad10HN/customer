package io.roomscanner.customer.commerce.adapters.out;

import static org.assertj.core.api.Assertions.*;

import com.stripe.StripeClient;
import com.sun.net.httpserver.HttpServer;
import io.roomscanner.customer.commerce.application.DeclineReason;
import io.roomscanner.customer.commerce.application.PaymentPort;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Runs the adapter against a local stand-in for the Stripe API. Nothing leaves the machine. */
class StripePaymentAdapterTest {
  record Call(
      String method,
      String path,
      String query,
      String body,
      String idempotencyKey,
      String connectedAccount) {}

  private final UUID attempt = UUID.randomUUID();
  private final List<Call> calls = new ArrayList<>();
  private final Map<String, String[]> replies = new HashMap<>();
  private final Map<String, String> hotels = new HashMap<>(Map.of("pi_ok", "acct_hotel"));
  private HttpServer server;
  private StripePaymentAdapter adapter;

  @BeforeEach
  void start() throws IOException {
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext(
        "/",
        exchange -> {
          try (exchange) {
            var body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            var path = exchange.getRequestURI().getPath();
            var method = exchange.getRequestMethod();
            calls.add(
                new Call(
                    method,
                    path,
                    exchange.getRequestURI().getQuery(),
                    URLDecoder.decode(body, StandardCharsets.UTF_8),
                    exchange.getRequestHeaders().getFirst("Idempotency-Key"),
                    exchange.getRequestHeaders().getFirst("Stripe-Account")));
            var route = method + " " + path;
            var query = exchange.getRequestURI().getQuery();
            // A later page of a Stripe list is the same route with a cursor.
            var nextPage =
                query != null && query.contains("starting_after")
                    ? replies.get(route + "?next")
                    : null;
            var reply =
                nextPage != null
                    ? nextPage
                    : replies.getOrDefault(route, new String[] {"404", "{}"});
            var bytes = reply[1].getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(Integer.parseInt(reply[0]), bytes.length);
            exchange.getResponseBody().write(bytes);
          }
        });
    server.start();
    reply("GET /v1/account", 200, "{\"id\":\"acct_test_1\",\"object\":\"account\"}");
    adapter =
        new StripePaymentAdapter(
            StripeClient.builder()
                .setApiKey("sk_test_local")
                .setApiBase("http://127.0.0.1:" + server.getAddress().getPort())
                .setMaxNetworkRetries(0)
                .build(),
            payment -> Optional.ofNullable(hotels.get(payment)));
  }

  @AfterEach
  void stop() {
    server.stop(0);
  }

  private void reply(String route, int status, String json) {
    replies.put(route, new String[] {String.valueOf(status), json});
  }

  @Test
  void recoversOnlyTheOriginalRefundAndNeverPostsAnother() {
    reply(
        "GET /v1/refunds",
        200,
        """
        {"object":"list","has_more":false,"data":[{"id":"re_1","object":"refund","status":"succeeded",
        "amount":25950,"currency":"usd","payment_intent":"pi_ok","metadata":{"actionId":"%s"}}]}
        """
            .formatted(attempt));
    assertThat(adapter.lookupRefund(attempt, "pi_other")).isEmpty();
    assertThat(adapter.lookupRefund(UUID.randomUUID(), "pi_ok")).isEmpty();
    assertThat(adapter.lookupRefund(attempt, "pi_ok").orElseThrow().reference()).isEqualTo("re_1");
    assertThat(calls).noneMatch(call -> call.method().equals("POST"));
  }

  private String intent(String id, String status, UUID owner) {
    return """
        {"id":"%s","object":"payment_intent","status":"%s","amount":25950,"amount_received":25950,
         "currency":"usd","metadata":{"attemptId":"%s"},
         "latest_charge":{"id":"ch_1","object":"charge","created":1797699900,"captured":true,
           "balance_transaction":{"id":"txn_1","object":"balance_transaction","created":1797700000}}}"""
        .formatted(id, status, owner);
  }

  private Call last(String method, String path) {
    return calls.stream()
        .filter(c -> c.method().equals(method) && c.path().equals(path))
        .reduce((a, b) -> b)
        .orElseThrow(() -> new AssertionError(method + " " + path + " not called: " + calls));
  }

  private String refundPage(String id, String status, boolean more) {
    return """
        {"object":"list","has_more":%s,"data":[{"id":"%s","object":"refund","status":"%s",
        "amount":25950,"currency":"usd","payment_intent":"pi_ok","metadata":{"actionId":"%s"}}]}
        """
        .formatted(more, id, status, attempt);
  }

  @ParameterizedTest
  @CsvSource({"failed,succeeded", "succeeded,failed", "pending,succeeded", "succeeded,pending"})
  void conflictingRefundsStayPendingInEitherOrder(String first, String second) {
    reply("GET /v1/refunds", 200, refundPage("re_1", first, true));
    reply("GET /v1/refunds?next", 200, refundPage("re_2", second, false));
    assertThat(adapter.lookupRefund(attempt, "pi_ok")).isEmpty();
    assertThat(calls).noneMatch(call -> call.method().equals("POST"));
  }

  @Test
  void unmatchedOrWrongPaymentRefundAlongsideAnExactMatchStaysUnresolved() {
    reply("GET /v1/refunds", 200, refundPage("re_match", "succeeded", true));
    for (String second :
        new String[] {
          refundPage("re_unmatched", "pending", false)
              .replace(attempt.toString(), UUID.randomUUID().toString()),
          refundPage("re_foreign", "succeeded", false).replace("pi_ok", "pi_other")
        }) {
      reply("GET /v1/refunds?next", 200, second);
      assertThat(adapter.lookupRefund(attempt, "pi_ok")).isEmpty();
    }
    assertThat(calls)
        .filteredOn(call -> call.path().equals("/v1/refunds"))
        .allMatch(
            call -> call.method().equals("GET") && call.query().contains("payment_intent=pi_ok"))
        .anyMatch(call -> call.query().contains("starting_after=re_match"));
    assertThat(calls).noneMatch(call -> call.method().equals("POST"));
  }

  @Test
  void noRefundOrOnlyUnmatchedPendingRefundDoesNotAuthorizeAWrite() {
    reply("GET /v1/refunds", 200, "{\"object\":\"list\",\"has_more\":false,\"data\":[]}");
    assertThat(adapter.lookupRefund(attempt, "pi_ok")).isEmpty();
    reply(
        "GET /v1/refunds",
        200,
        refundPage("re_unmatched", "pending", false)
            .replace(attempt.toString(), UUID.randomUUID().toString()));
    assertThat(adapter.lookupRefund(attempt, "pi_ok")).isEmpty();
    assertThat(calls).noneMatch(call -> !call.method().equals("GET"));
  }

  @Test
  void anEarlyMatchRequiresProofThatPaginationEnded() {
    reply("GET /v1/refunds", 200, refundPage("re_1", "succeeded", true));
    reply("GET /v1/refunds?next", 200, "{\"object\":\"list\",\"data\":[]}");
    assertThat(adapter.lookupRefund(attempt, "pi_ok")).isEmpty();
    reply("GET /v1/refunds?next", 200, "{\"object\":\"list\",\"has_more\":false,\"data\":[]}");
    assertThat(adapter.lookupRefund(attempt, "pi_ok").orElseThrow().reference()).isEqualTo("re_1");
    assertThat(calls).noneMatch(call -> call.method().equals("POST"));
  }

  @Test
  void anEarlyMatchCannotHideAnUnavailableRefundPage() {
    reply("GET /v1/refunds", 200, refundPage("re_1", "succeeded", true));
    reply("GET /v1/refunds?next", 500, "{\"error\":{\"type\":\"api_error\"}}");
    assertThatThrownBy(() -> adapter.lookupRefund(attempt, "pi_ok"))
        .isInstanceOf(IllegalStateException.class);
    assertThat(calls).noneMatch(call -> call.method().equals("POST"));
  }

  @Test
  void refundPageThatFailsLaterIsUnavailableNotACrash() {
    reply(
        "GET /v1/refunds",
        200,
        """
        {"object":"list","has_more":true,"data":[{"id":"re_other","object":"refund",
        "status":"succeeded","amount":1,"currency":"usd","payment_intent":"pi_ok","metadata":{}}]}
        """);
    reply("GET /v1/refunds?next", 500, "{\"error\":{\"type\":\"api_error\"}}");

    assertThatThrownBy(() -> adapter.lookupRefund(attempt, "pi_ok"))
        .isInstanceOf(IllegalStateException.class);
    assertThat(calls).noneMatch(call -> call.method().equals("POST"));
  }

  @Test
  void liveKeysAreRefusedSoTheDemoCannotMoveRealMoney() {
    assertThatThrownBy(() -> new StripePaymentAdapter("sk_live_123", null))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageNotContaining("sk_live_123");
  }

  @ParameterizedTest
  @ValueSource(
      strings = {"", "sk_test_", "sk_test_has space", "pk_test_public", "rk_test_restricted"})
  void absentMalformedOrWrongTypeSecretNeverCreatesStripeClient(String key) {
    assertThatThrownBy(() -> new StripePaymentAdapter(key, null))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage("Only a Stripe test-mode secret key is allowed");
  }

  @Test
  void aTokenFromAnotherAccountIsRefusedWithoutAnotherChargeOrFixtureFallback() {
    // A test-mode publishable key cannot by its prefix prove it belongs to the configured
    // secret's account. Exercise the provider rejection when that account cannot find the token.
    reply(
        "POST /v1/payment_intents",
        400,
        """
        {"error":{"type":"invalid_request_error","code":"resource_missing",
          "message":"No such ConfirmationToken","param":"confirmation_token"}}
        """);
    assertThatThrownBy(() -> adapter.capture(attempt, "ctoken_other_account", "USD", 25950))
        .isInstanceOf(PaymentPort.NotCharged.class);
    assertThat(calls.stream().filter(c -> c.method().equals("POST"))).hasSize(1);
    assertThat(last("POST", "/v1/payment_intents").body())
        .contains("confirmation_token=ctoken_other_account")
        .doesNotContain("payment_method=");
  }

  @Test
  void accountComesFromTheConfiguredStripeKey() {
    assertThat(adapter.account()).isEqualTo("acct_test_1");
  }

  @Test
  void approvedTestCardCapturesOnceWithTheAttemptAsIdempotencyKey() {
    reply("POST /v1/payment_intents", 200, intent("pi_ok", "succeeded", attempt));

    var result = adapter.capture(attempt, "demo_success", "USD", 25950);

    var call = last("POST", "/v1/payment_intents");
    assertThat(call.idempotencyKey()).isEqualTo("capture-" + attempt);
    assertThat(call.body())
        .contains("amount=25950", "currency=usd", "confirm=true")
        .contains("payment_method=pm_card_visa")
        .contains("metadata[attemptId]=" + attempt)
        .contains("automatic_payment_methods[allow_redirects]=never");
    assertThat(result.status()).isEqualTo("SUCCESS");
    assertThat(result.reference()).isEqualTo("pi_ok");
    assertThat(result.account()).isEqualTo("acct_test_1");
    assertThat(result.currency()).isEqualTo("USD");
    assertThat(result.amountMinor()).isEqualTo(25950);
    assertThat(result.capturedAt()).isEqualTo(Instant.ofEpochSecond(1797700000));
  }

  @Test
  void cardFormTokenIsConfirmedAsAConfirmationToken() {
    reply("POST /v1/payment_intents", 200, intent("pi_card", "succeeded", attempt));

    var result = adapter.capture(attempt, "ctoken_card1", "USD", 25950);

    assertThat(last("POST", "/v1/payment_intents").body())
        .contains("confirmation_token=ctoken_card1", "confirm=true")
        // Stripe refuses a card-only form's token unless the intent names the same types.
        .contains("allowed_payment_method_types[0]=card")
        .doesNotContain("payment_method=", "automatic_payment_methods");
    assertThat(result.status()).isEqualTo("SUCCESS");
    assertThat(adapter.acceptsCardTokens()).isTrue();
  }

  @Test
  void bankChallengeSecretIsOfferedOnlyWhileTheBankWaitsForTheCustomer() {
    reply(
        "GET /v1/payment_intents/pi_3ds",
        200,
        intent("pi_3ds", "requires_action", attempt)
            .replace(
                "\"object\":\"payment_intent\"",
                "\"object\":\"payment_intent\",\"client_secret\":\"pi_3ds_secret_x\""));
    reply("GET /v1/payment_intents/pi_ok", 200, intent("pi_ok", "succeeded", attempt));

    assertThat(adapter.nextActionSecret(attempt, "pi_3ds")).contains("pi_3ds_secret_x");
    assertThat(adapter.nextActionSecret(attempt, "pi_ok")).isEmpty();
  }

  @Test
  void bankChallengeSecretIsNeverOfferedForAnotherAttempt() {
    reply(
        "GET /v1/payment_intents/pi_3ds",
        200,
        intent("pi_3ds", "requires_action", UUID.randomUUID())
            .replace(
                "\"object\":\"payment_intent\"",
                "\"object\":\"payment_intent\",\"client_secret\":\"pi_3ds_secret_x\""));

    assertThatThrownBy(() -> adapter.nextActionSecret(attempt, "pi_3ds"))
        .isInstanceOf(IllegalStateException.class);
  }

  @Test
  void wholeWonAmountsAreSentUnchanged() {
    reply(
        "POST /v1/payment_intents",
        200,
        intent("pi_krw", "succeeded", attempt).replace("\"usd\"", "\"krw\""));

    var result = adapter.capture(attempt, "demo_success", "KRW", 25950);

    assertThat(last("POST", "/v1/payment_intents").body()).contains("amount=25950", "currency=krw");
    assertThat(result.currency()).isEqualTo("KRW");
  }

  @Test
  void declinedTestCardIsADeclineWithItsReference() {
    reply(
        "POST /v1/payment_intents",
        402,
        """
        {"error":{"type":"card_error","code":"card_declined","message":"Your card was declined.",
         "payment_intent":%s}}"""
            .formatted(intent("pi_no", "requires_payment_method", attempt)));

    var result = adapter.capture(attempt, "demo_decline", "USD", 25950);

    assertThat(last("POST", "/v1/payment_intents").body())
        .contains("payment_method=pm_card_chargeDeclined");
    assertThat(result.status()).isEqualTo("DECLINED");
    assertThat(result.reference()).isEqualTo("pi_no");
    assertThat(result.declineReason()).isEqualTo(DeclineReason.ISSUER_DECLINED);
  }

  @ParameterizedTest
  @CsvSource({
    "card_declined,insufficient_funds,INSUFFICIENT_FUNDS",
    "expired_card,expired_card,CARD_EXPIRED",
    "expired_card,,CARD_EXPIRED",
    "incorrect_cvc,,INVALID_PAYMENT_DETAILS",
    "incorrect_number,,INVALID_PAYMENT_DETAILS",
    "invalid_expiry_year,,INVALID_PAYMENT_DETAILS",
    "card_declined,card_not_supported,PAYMENT_METHOD_UNSUPPORTED",
    "card_declined,currency_not_supported,PAYMENT_METHOD_UNSUPPORTED",
    "card_declined,do_not_honor,ISSUER_DECLINED",
    "card_declined,generic_decline,ISSUER_DECLINED",
    // Fraud signals and reserved authentication never reach the customer as a specific reason.
    "card_declined,stolen_card,OTHER",
    "card_declined,fraudulent,OTHER",
    "card_declined,authentication_required,OTHER",
    "processing_error,,OTHER"
  })
  void stripeRefusalsMapToTheContractReasonOnly(String code, String declineCode, String reason) {
    reply(
        "POST /v1/payment_intents",
        402,
        """
        {"error":{"type":"card_error","code":"%s",%s"message":"Raw issuer text 0420",
         "payment_intent":%s}}"""
            .formatted(
                code,
                declineCode == null ? "" : "\"decline_code\":\"" + declineCode + "\",",
                intent("pi_no", "requires_payment_method", attempt)));

    var result = adapter.capture(attempt, "demo_decline", "USD", 25950);

    assertThat(result.declineReason()).isEqualTo(DeclineReason.valueOf(reason));
    assertThat(result.toString()).doesNotContain("Raw issuer text");
  }

  @Test
  void authenticationRequiredStaysPending() {
    reply("POST /v1/payment_intents", 200, intent("pi_3ds", "requires_action", attempt));

    var result = adapter.capture(attempt, "demo_pending", "USD", 25950);

    assertThat(last("POST", "/v1/payment_intents").body())
        .contains("payment_method=pm_card_authenticationRequired");
    assertThat(result.status()).isEqualTo("PENDING");
    assertThat(result.reference()).isEqualTo("pi_3ds");
    assertThat(result.capturedAt()).isNull();
  }

  @Test
  void lostResponseChargesStripeButReportsNoEvidence() {
    reply("POST /v1/payment_intents", 200, intent("pi_lost", "succeeded", attempt));

    var result = adapter.capture(attempt, "demo_lost", "USD", 25950);

    assertThat(last("POST", "/v1/payment_intents").body()).contains("pm_card_visa");
    assertThat(result.status()).isEqualTo("PENDING");
    assertThat(result.reference()).isNull();
  }

  @Test
  void unreachableStripeIsNotADecline() {
    reply("POST /v1/payment_intents", 500, "{\"error\":{\"type\":\"api_error\"}}");

    assertThatThrownBy(() -> adapter.capture(attempt, "demo_success", "USD", 25950))
        .isInstanceOf(IllegalStateException.class);
  }

  @Test
  void cardDetailsStripeRefusesBeforeAnyPaymentAreNotACharge() {
    reply(
        "POST /v1/payment_intents",
        400,
        "{\"error\":{\"type\":\"invalid_request_error\",\"code\":\"resource_missing\"}}");

    assertThatThrownBy(() -> adapter.capture(attempt, "ctoken_expired", "USD", 25950))
        .isInstanceOf(PaymentPort.NotCharged.class);
  }

  @Test
  void firstCardAttemptSharesTheAttemptKeySoAnEarlierChargeCannotRepeat() {
    reply("POST /v1/payment_intents", 200, intent("pi_card", "succeeded", attempt));

    adapter.capture(attempt, "ctoken_first", "USD", 25950, 1);

    assertThat(last("POST", "/v1/payment_intents").idempotencyKey())
        .isEqualTo("capture-" + attempt);
  }

  @Test
  void cardAttemptAfterAProvenRefusalGetsItsOwnKey() {
    reply("POST /v1/payment_intents", 200, intent("pi_card", "succeeded", attempt));

    adapter.capture(attempt, "ctoken_fresh", "USD", 25950, 2);

    assertThat(last("POST", "/v1/payment_intents").idempotencyKey())
        .isEqualTo("capture-" + attempt + "-2");
  }

  @Test
  void refusalAfterStripeCreatedThePaymentStaysUnresolved() {
    reply(
        "POST /v1/payment_intents",
        400,
        "{\"error\":{\"type\":\"invalid_request_error\",\"payment_intent\":"
            + intent("pi_made", "requires_payment_method", attempt)
            + "}}");

    assertThatThrownBy(() -> adapter.capture(attempt, "ctoken_x", "USD", 25950))
        .isInstanceOf(IllegalStateException.class);
  }

  @Test
  void lookupByReferenceRejectsAnotherAttemptsPayment() {
    reply(
        "GET /v1/payment_intents/pi_other",
        200,
        intent("pi_other", "succeeded", UUID.randomUUID()));

    assertThatThrownBy(() -> adapter.lookup(attempt, "pi_other"))
        .isInstanceOf(IllegalStateException.class);
  }

  @Test
  void anAuthorizationAloneCannotProveTheTimeOfCapture() {
    reply(
        "GET /v1/payment_intents/pi_ok",
        200,
        intent("pi_ok", "succeeded", attempt).replace("\"captured\":true", "\"captured\":false"));

    assertThat(adapter.lookup(attempt, "pi_ok").orElseThrow().capturedAt()).isNull();
  }

  @Test
  void lookupPreservesTheOriginalDeclineCategory() {
    reply(
        "GET /v1/payment_intents/pi_no",
        200,
        intent("pi_no", "requires_payment_method", attempt)
            .replace(
                "\"latest_charge\"",
                "\"last_payment_error\":{\"code\":\"expired_card\"},\"latest_charge\""));
    assertThat(adapter.lookup(attempt, "pi_no").orElseThrow().declineReason())
        .isEqualTo(DeclineReason.CARD_EXPIRED);
  }

  @Test
  void lookupByReferenceReturnsTheCapture() {
    reply("GET /v1/payment_intents/pi_ok", 200, intent("pi_ok", "succeeded", attempt));

    var result = adapter.lookup(attempt, "pi_ok").orElseThrow();

    assertThat(result.status()).isEqualTo("SUCCESS");
    assertThat(result.capturedAt()).isEqualTo(Instant.ofEpochSecond(1797700000));
  }

  @Test
  void lookupWithoutReferenceSearchesByAttemptAndTreatsAbsenceAsUnknown() {
    reply(
        "GET /v1/payment_intents/search",
        200,
        "{\"object\":\"search_result\",\"has_more\":false,\"data\":[]}");

    assertThat(adapter.lookup(attempt, null)).isEmpty();
    assertThat(calls.getLast().path()).isEqualTo("/v1/payment_intents/search");
  }

  @Test
  void lookupWithoutReferenceFindsTheLostCapture() {
    reply(
        "GET /v1/payment_intents/search",
        200,
        "{\"object\":\"search_result\",\"has_more\":false,\"data\":["
            + intent("pi_lost", "succeeded", attempt)
            + "]}");
    reply("GET /v1/payment_intents/pi_lost", 200, intent("pi_lost", "succeeded", attempt));

    var result = adapter.lookup(attempt, null).orElseThrow();

    assertThat(result.reference()).isEqualTo("pi_lost");
    assertThat(result.status()).isEqualTo("SUCCESS");
  }

  @ParameterizedTest
  @CsvSource({"pi_ok,pi_no", "pi_no,pi_ok"})
  void twoPaymentsForOneAttemptStayUnknownInEitherOrder(String first, String second) {
    reply(
        "GET /v1/payment_intents/search",
        200,
        "{\"object\":\"search_result\",\"has_more\":false,\"data\":["
            + intent(
                first, first.equals("pi_ok") ? "succeeded" : "requires_payment_method", attempt)
            + ","
            + intent(
                second, second.equals("pi_ok") ? "succeeded" : "requires_payment_method", attempt)
            + "]}");

    assertThat(adapter.lookup(attempt, null)).isEmpty();
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "",
        "\"has_more\":null,",
        "\"has_more\":true,\"next_page\":\"p2\",",
        "\"has_more\":false,\"next_page\":\"p2\","
      })
  void anIncompleteSearchPageStaysUnknown(String pagination) {
    reply(
        "GET /v1/payment_intents/search",
        200,
        "{\"object\":\"search_result\","
            + pagination
            + "\"data\":["
            + intent("pi_lost", "succeeded", attempt)
            + "]}");

    assertThat(adapter.lookup(attempt, null)).isEmpty();
  }

  @Test
  void refundIsIdempotentPerAction() {
    var action = UUID.randomUUID();
    reply(
        "POST /v1/refunds",
        200,
        """
        {"id":"re_1","object":"refund","status":"succeeded","amount":25950,"currency":"usd",
         "payment_intent":"pi_ok"}""");

    var result = adapter.settle(action, "REFUND", "pi_ok", "USD", 25950);

    var call = last("POST", "/v1/refunds");
    assertThat(call.body()).contains("metadata[actionId]=" + action);
    assertThat(call.idempotencyKey()).isEqualTo("refund-" + action);
    assertThat(call.body()).contains("payment_intent=pi_ok", "amount=25950");
    assertThat(result.status()).isEqualTo("SUCCESS");
    assertThat(result.reference()).isEqualTo("re_1");
    assertThat(result.currency()).isEqualTo("USD");
  }

  @Test
  void pendingRefundStaysPending() {
    reply(
        "POST /v1/refunds",
        200,
        """
        {"id":"re_2","object":"refund","status":"pending","amount":25950,"currency":"usd"}""");

    assertThat(adapter.settle(UUID.randomUUID(), "REFUND", "pi_ok", "USD", 25950).status())
        .isEqualTo("PENDING");
  }

  @Test
  void aBookingPaymentIsHeldFirstAndCollectedSeparately() {
    reply("POST /v1/payment_intents", 200, intent("pi_ok", "requires_capture", attempt));
    reply("POST /v1/payment_intents/pi_ok/capture", 200, intent("pi_ok", "succeeded", attempt));

    var held = adapter.capture(attempt, "demo_success", "USD", 25950);

    assertThat(last("POST", "/v1/payment_intents").body()).contains("capture_method=manual");
    assertThat(held.status()).isEqualTo("AUTHORIZED");
    assertThat(held.reference()).isEqualTo("pi_ok");
    assertThat(held.capturedAt()).isNull();

    reply("GET /v1/payment_intents/pi_ok", 200, intent("pi_ok", "requires_capture", attempt));
    var collected = adapter.collect(attempt, "pi_ok");

    assertThat(last("POST", "/v1/payment_intents/pi_ok/capture").idempotencyKey())
        .isEqualTo("collect-" + attempt);
    assertThat(collected.status()).isEqualTo("SUCCESS");
    assertThat(collected.capturedAt()).isEqualTo(Instant.ofEpochSecond(1797700000));
  }

  @Test
  void aPremiumCardPaymentIsCollectedAtOnce() {
    reply("POST /v1/payment_intents", 200, intent("pi_card", "succeeded", attempt));

    adapter.capture(attempt, "ctoken_first", "USD", 10000, 1);

    assertThat(last("POST", "/v1/payment_intents").body()).contains("capture_method=automatic");
  }

  @Test
  void anUnusedHoldIsCancelledSoNothingIsCollected() {
    reply("GET /v1/payment_intents/pi_ok", 200, intent("pi_ok", "requires_capture", attempt));
    reply("POST /v1/payment_intents/pi_ok/cancel", 200, intent("pi_ok", "canceled", attempt));

    assertThat(adapter.cancelHold(attempt, "pi_ok").status()).isEqualTo("DECLINED");
    assertThat(calls).noneMatch(call -> call.path().endsWith("/capture"));
  }

  @Test
  void aHoldThatWasAlreadyCollectedIsReadNotCollectedAgain() {
    reply("GET /v1/payment_intents/pi_ok", 200, intent("pi_ok", "succeeded", attempt));

    assertThat(adapter.collect(attempt, "pi_ok").status()).isEqualTo("SUCCESS");
    assertThat(adapter.cancelHold(attempt, "pi_ok").status()).isEqualTo("SUCCESS");
    assertThat(calls).noneMatch(call -> call.method().equals("POST"));
  }

  @Test
  void anUnansweredCollectionStaysUnresolved() {
    reply("GET /v1/payment_intents/pi_ok", 200, intent("pi_ok", "requires_capture", attempt));
    reply("POST /v1/payment_intents/pi_ok/capture", 500, "{\"error\":{\"type\":\"api_error\"}}");
    reply("POST /v1/payment_intents/pi_ok/cancel", 500, "{\"error\":{\"type\":\"api_error\"}}");

    assertThatThrownBy(() -> adapter.collect(attempt, "pi_ok"))
        .isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(() -> adapter.cancelHold(attempt, "pi_ok"))
        .isInstanceOf(IllegalStateException.class);
  }

  private final UUID action = UUID.randomUUID();

  private void hotelCanReceive() {
    hotelCapabilities("active", "active");
    reply(
        "GET /v1/balance_settings",
        200,
        """
        {"object":"balance_settings","payments":{"payouts":{"schedule":{"interval":"manual"}}}}""");
    reply("GET /v1/payment_intents/pi_ok", 200, paidIn("usd", 25950));
  }

  private void hotelCapabilities(String transfers, String payouts) {
    reply(
        "GET /v2/core/accounts/acct_hotel",
        200,
        """
        {"id":"acct_hotel","object":"v2.core.account","configuration":{"recipient":{"capabilities":
          {"stripe_balance":{"stripe_transfers":{"status":"%s"},"payouts":{"status":"%s"}}}}}}"""
            .formatted(transfers, payouts));
  }

  private String paidIn(String settlementCurrency, long settledAmount) {
    return intent("pi_ok", "succeeded", attempt)
        .replace(
            "\"object\":\"balance_transaction\"",
            "\"object\":\"balance_transaction\",\"amount\":"
                + settledAmount
                + ",\"currency\":\""
                + settlementCurrency
                + "\"");
  }

  private String transfer(String id, UUID owner) {
    return """
        {"id":"%s","object":"transfer","amount":25950,"currency":"usd","destination":"acct_hotel",
         "source_transaction":"ch_1",
         "metadata":{"actionId":"%s","orderCurrency":"USD","orderAmount":"25950"}}"""
        .formatted(id, owner);
  }

  private static String list(boolean more, String... items) {
    return "{\"object\":\"list\",\"has_more\":"
        + more
        + ",\"data\":["
        + String.join(",", items)
        + "]}";
  }

  @Test
  void aReleaseTransfersTheCapturedChargeToTheHotelsAccount() {
    hotelCanReceive();
    reply("POST /v1/transfers", 200, transfer("tr_1", action));

    var result = adapter.settle(action, "RELEASE", "pi_ok", "USD", 25950);

    var call = last("POST", "/v1/transfers");
    assertThat(call.idempotencyKey()).startsWith("release-" + action);
    assertThat(call.body())
        .contains("amount=25950", "currency=usd", "destination=acct_hotel")
        .contains("source_transaction=ch_1", "metadata[actionId]=" + action);
    assertThat(result.status()).isEqualTo("SUCCESS");
    assertThat(result.reference()).isEqualTo("tr_1");
    assertThat(calls).noneMatch(c -> c.path().endsWith("/capture"));
  }

  /** An Australian Stripe account settles a USD charge in AUD and can only move the AUD. */
  @Test
  void convertedMoneyMovesInTheSettlementCurrencyAndIsReportedInTheOrdersCurrency() {
    hotelCanReceive();
    reply("GET /v1/payment_intents/pi_ok", 200, paidIn("aud", 39000));
    var converted =
        transfer("tr_1", action)
            .replace("25950,\"currency\":\"usd\"", "39000,\"currency\":\"aud\"");
    reply("POST /v1/transfers", 200, converted);
    reply("GET /v1/transfers/tr_1", 200, converted);
    reply(
        "GET /v1/balance",
        200,
        """
        {"object":"balance","available":[{"amount":39000,"currency":"aud"}]}""");
    reply(
        "POST /v1/payouts",
        200,
        payout("paid").replace("25950,\"currency\":\"usd\"", "39000,\"currency\":\"aud\""));
    reply(
        "POST /v1/transfers/tr_1/reversals",
        200,
        """
        {"id":"trr_1","object":"transfer_reversal","amount":39000,"currency":"aud","transfer":"tr_1",
         "metadata":{"actionId":"%s","orderCurrency":"USD","orderAmount":"25950"}}"""
            .formatted(action));

    for (var step :
        Map.of(
                "RELEASE", "/v1/transfers",
                "PAYOUT", "/v1/payouts",
                "REVERSAL", "/v1/transfers/tr_1/reversals")
            .entrySet()) {
      var original = step.getKey().equals("RELEASE") ? "pi_ok" : "tr_1";
      var result = adapter.settle(action, step.getKey(), original, "USD", 25950);

      assertThat(last("POST", step.getValue()).body())
          .contains("amount=39000", "metadata[orderAmount]=25950", "metadata[orderCurrency]=USD");
      assertThat(result.status()).isEqualTo("SUCCESS");
      assertThat(result.currency()).isEqualTo("USD");
      assertThat(result.amountMinor()).isEqualTo(25950);
      assertThat(result.moved()).isEqualTo(new PaymentPort.Moved("AUD", 39000, "acct_hotel"));
    }
    assertThat(last("POST", "/v1/transfers").body()).contains("currency=aud");
    assertThat(last("POST", "/v1/payouts").body()).contains("currency=aud");
  }

  @Test
  void aHotelThatCannotReceiveMoneyIsLeftWaitingAndNothingIsSent() {
    hotelCanReceive();
    assertThat(adapter.settle(action, "RELEASE", "pi_no_hotel", "USD", 25950).status())
        .isEqualTo("NOT_SENT");

    hotelCapabilities("pending", "active");
    assertThat(adapter.settle(action, "RELEASE", "pi_ok", "USD", 25950).status())
        .isEqualTo("NOT_SENT");

    reply("GET /v2/core/accounts/acct_hotel", 200, "{\"closed\":true}");
    assertThat(adapter.settle(action, "RELEASE", "pi_ok", "USD", 25950).status())
        .isEqualTo("NOT_SENT");
    reply("GET /v2/core/accounts/acct_hotel", 500, "{\"error\":{\"type\":\"api_error\"}}");
    assertThat(adapter.settle(action, "RELEASE", "pi_ok", "USD", 25950).status())
        .isEqualTo("NOT_SENT");

    hotelCanReceive();
    reply("GET /v1/payment_intents/pi_ok", 500, "{\"error\":{\"type\":\"api_error\"}}");
    assertThat(adapter.settle(action, "RELEASE", "pi_ok", "USD", 25950).status())
        .isEqualTo("NOT_SENT");
    assertThat(calls).noneMatch(call -> call.method().equals("POST"));
  }

  @Test
  void activeTransfersAndManualSchedulingAreInsufficientUntilBankPayoutsAreActive() {
    hotelCanReceive();
    reply("POST /v1/transfers", 200, transfer("tr_1", action));
    hotelCapabilities("active", "inactive");
    assertThat(adapter.settle(action, "RELEASE", "pi_ok", "USD", 25950).status())
        .isEqualTo("NOT_SENT");
    assertThat(calls).noneMatch(call -> call.path().equals("/v1/transfers"));

    hotelCapabilities("active", "active");
    assertThat(adapter.settle(action, "RELEASE", "pi_ok", "USD", 25950).status())
        .isEqualTo("SUCCESS");
    assertThat(calls).filteredOn(call -> call.path().equals("/v1/transfers")).hasSize(1);
  }

  @Test
  void aRecoveredAccountNeedsAConfirmedManualScheduleBeforeAnyTransfer() {
    hotelCanReceive();
    reply("POST /v1/transfers", 200, transfer("tr_1", action));
    reply("GET /v1/balance_settings", 500, "{\"error\":{\"type\":\"api_error\"}}");
    assertThat(adapter.settle(action, "RELEASE", "pi_ok", "USD", 25950).status())
        .isEqualTo("NOT_SENT");

    for (var settings :
        List.of(
            "{\"object\":\"balance_settings\"}",
            "{\"payments\":{\"payouts\":{}}}",
            "{\"payments\":{\"payouts\":{\"schedule\":{\"interval\":\"daily\"}}}}")) {
      reply("GET /v1/balance_settings", 200, settings);
      assertThat(adapter.settle(action, "RELEASE", "pi_ok", "USD", 25950).status())
          .isEqualTo("NOT_SENT");
    }
    assertThat(calls).noneMatch(call -> call.method().equals("POST"));

    hotelCanReceive();
    assertThat(adapter.settle(action, "RELEASE", "pi_ok", "USD", 25950).status())
        .isEqualTo("SUCCESS");
    assertThat(last("GET", "/v1/balance_settings").connectedAccount()).isEqualTo("acct_hotel");
    assertThat(calls).filteredOn(call -> call.path().equals("/v1/transfers")).hasSize(1);
  }

  @Test
  void aRefusedTransferHasFailedButAnUnansweredOneIsUnknown() {
    hotelCanReceive();
    reply("POST /v1/transfers", 400, "{\"error\":{\"type\":\"invalid_request_error\"}}");
    assertThat(adapter.settle(action, "RELEASE", "pi_ok", "USD", 25950).status())
        .isEqualTo("FAILED");

    for (int status : new int[] {409, 500}) {
      reply("POST /v1/transfers", status, "{\"error\":{\"type\":\"api_error\"}}");
      assertThatThrownBy(() -> adapter.settle(action, "RELEASE", "pi_ok", "USD", 25950))
          .isInstanceOf(IllegalStateException.class);
    }
  }

  @Test
  void aReversalTakesTheOriginalTransferBackOnce() {
    reply("POST /v1/transfers/tr_1/reversals", 200, reversal("trr_1"));
    reply("GET /v1/transfers/tr_1", 200, transfer("tr_1", action));

    var result = adapter.settle(action, "REVERSAL", "tr_1", "USD", 25950);

    var call = last("POST", "/v1/transfers/tr_1/reversals");
    assertThat(call.idempotencyKey()).startsWith("reversal-" + action);
    assertThat(call.body()).contains("amount=25950", "metadata[actionId]=" + action);
    assertThat(result.status()).isEqualTo("SUCCESS");
    assertThat(result.reference()).isEqualTo("trr_1");
  }

  private String reversal(String id) {
    return """
        {"id":"%s","object":"transfer_reversal","amount":25950,"currency":"usd","transfer":"tr_1",
         "metadata":{"actionId":"%s","orderCurrency":"USD","orderAmount":"25950"}}"""
        .formatted(id, action);
  }

  /** Stripe replays a stored refusal for a reused key, even after the hotel's balance recovers. */
  @Test
  void aReversalRefusedForLowBalanceIsAskedAgainUnderANewKey() {
    reply("GET /v1/transfers/tr_1", 200, transfer("tr_1", action));
    reply(
        "POST /v1/transfers/tr_1/reversals",
        400,
        "{\"error\":{\"type\":\"invalid_request_error\",\"code\":\"balance_insufficient\"}}");

    assertThat(adapter.settle(action, "REVERSAL", "tr_1", "USD", 25950).status())
        .isEqualTo("NOT_SENT");
    var firstKey = last("POST", "/v1/transfers/tr_1/reversals").idempotencyKey();
    adapter.settle(action, "REVERSAL", "tr_1", "USD", 25950);

    assertThat(last("POST", "/v1/transfers/tr_1/reversals").idempotencyKey())
        .isNotEqualTo(firstKey);
  }

  private void hotelBalance(long available) {
    reply("GET /v1/transfers/tr_1", 200, transfer("tr_1", action));
    reply(
        "GET /v1/balance",
        200,
        """
        {"object":"balance","available":[{"amount":%d,"currency":"usd"}]}"""
            .formatted(available));
  }

  private String payout(String status) {
    return """
        {"id":"po_1","object":"payout","status":"%s","amount":25950,"currency":"usd",
         "metadata":{"actionId":"%s","orderCurrency":"USD","orderAmount":"25950"}}"""
        .formatted(status, action);
  }

  @ParameterizedTest
  @CsvSource({
    "paid,SUCCESS",
    "pending,PENDING",
    "in_transit,PENDING",
    "failed,FAILED",
    "canceled,FAILED"
  })
  void aPayoutLeavesTheHotelsOwnAccountForItsBank(String stripeStatus, String expected) {
    hotelBalance(25950);
    reply("POST /v1/payouts", 200, payout(stripeStatus));

    var result = adapter.settle(action, "PAYOUT", "tr_1", "USD", 25950);

    var call = last("POST", "/v1/payouts");
    assertThat(call.connectedAccount()).isEqualTo("acct_hotel");
    assertThat(call.idempotencyKey()).startsWith("payout-" + action);
    assertThat(result.status()).isEqualTo(expected);
    assertThat(result.reference()).isEqualTo("po_1");
  }

  @Test
  void aPayoutWaitsUntilTheHotelsMoneyIsAvailable() {
    hotelBalance(25949);
    assertThat(adapter.settle(action, "PAYOUT", "tr_1", "USD", 25950).status())
        .isEqualTo("NOT_SENT");
    assertThat(calls).noneMatch(call -> call.method().equals("POST"));

    // Another payout can take the balance between the check and the request.
    hotelBalance(25950);
    reply(
        "POST /v1/payouts",
        400,
        "{\"error\":{\"type\":\"invalid_request_error\",\"code\":\"balance_insufficient\"}}");
    assertThat(adapter.settle(action, "PAYOUT", "tr_1", "USD", 25950).status())
        .isEqualTo("NOT_SENT");
  }

  /** Several bookings share one hotel account, so one payout can use up the balance. */
  @Test
  void aSecondPayoutFromASharedBalanceWaitsAndIsAskedAgainUnderANewKey() {
    hotelBalance(25950);
    reply("POST /v1/payouts", 200, payout("pending"));
    assertThat(adapter.settle(action, "PAYOUT", "tr_1", "USD", 25950).status())
        .isEqualTo("PENDING");

    hotelBalance(0);
    var second = UUID.randomUUID();
    reply("GET /v1/transfers/tr_2", 200, transfer("tr_2", second));
    assertThat(adapter.settle(second, "PAYOUT", "tr_2", "USD", 25950).status())
        .isEqualTo("NOT_SENT");
    assertThat(calls).filteredOn(call -> call.method().equals("POST")).hasSize(1);

    // Stripe can still refuse when both requests saw the same balance.
    hotelBalance(25950);
    reply(
        "POST /v1/payouts",
        400,
        "{\"error\":{\"type\":\"invalid_request_error\",\"code\":\"balance_insufficient\"}}");
    assertThat(adapter.settle(second, "PAYOUT", "tr_2", "USD", 25950).status())
        .isEqualTo("NOT_SENT");
    var refusedKey = last("POST", "/v1/payouts").idempotencyKey();
    reply("POST /v1/payouts", 200, payout("pending").replace(action.toString(), second.toString()));

    assertThat(adapter.settle(second, "PAYOUT", "tr_2", "USD", 25950).status())
        .isEqualTo("PENDING");
    assertThat(last("POST", "/v1/payouts").idempotencyKey()).isNotEqualTo(refusedKey);
  }

  private void hotelHistory() {
    hotelCanReceive();
    reply("GET /v1/transfers", 200, list(false, transfer("tr_1", action)));
    reply("GET /v1/transfers/tr_1/reversals", 200, list(false, reversal("trr_1")));
    reply("GET /v1/transfers/tr_1", 200, transfer("tr_1", action));
    reply("GET /v1/payouts", 200, list(false, payout("paid")));
  }

  private Optional<PaymentPort.Result> found(String operation) {
    return adapter.lookupTransfer(
        action, operation, operation.equals("RELEASE") ? "pi_ok" : "tr_1", null);
  }

  @Test
  void aLostTransferReplyIsRecoveredByReadingOnly() {
    hotelHistory();

    assertThat(found("RELEASE").orElseThrow().reference()).isEqualTo("tr_1");
    assertThat(last("GET", "/v1/transfers").query()).contains("transfer_group=group_pi_ok");
    assertThat(found("REVERSAL").orElseThrow().reference()).isEqualTo("trr_1");
    assertThat(found("PAYOUT").orElseThrow().status()).isEqualTo("SUCCESS");
    assertThat(last("GET", "/v1/payouts").connectedAccount()).isEqualTo("acct_hotel");
    assertThat(calls).noneMatch(call -> call.method().equals("POST"));
  }

  @ParameterizedTest
  @CsvSource({
    "RELEASE,/v1/transfers",
    "REVERSAL,/v1/transfers/tr_1/reversals",
    "PAYOUT,/v1/payouts"
  })
  void onlyACompleteHistoryWithOneMatchSettlesAnAction(String operation, String path) {
    hotelHistory();
    var match =
        replies.get("GET " + path)[1].replace(
            "\"has_more\":false", "\"url\":\"" + path + "\",\"has_more\":true");
    var unrelated = match.replace(action.toString(), UUID.randomUUID().toString());
    var lastPage = match.replace("\"has_more\":true", "\"has_more\":false");

    reply("GET " + path, 200, match);
    reply("GET " + path + "?next", 200, lastPage);
    assertThat(found(operation)).as("a duplicate on page two").isEmpty();

    reply("GET " + path + "?next", 500, "{\"error\":{\"type\":\"api_error\"}}");
    assertThatThrownBy(() -> found(operation))
        .as("an unreadable page two")
        .isInstanceOf(IllegalStateException.class);

    reply("GET " + path, 200, unrelated);
    reply("GET " + path + "?next", 200, lastPage);
    assertThat(found(operation).orElseThrow().status()).isEqualTo("SUCCESS");
    if (operation.equals("PAYOUT"))
      assertThat(last("GET", path).connectedAccount()).isEqualTo("acct_hotel");
    assertThat(calls).noneMatch(call -> call.method().equals("POST"));
  }

  @Test
  void aKnownPayoutIsReadDirectlyHoweverLongTheHotelsHistoryIs() {
    reply("GET /v1/transfers/tr_1", 200, transfer("tr_1", action));
    reply("GET /v1/payouts/po_1", 200, payout("paid"));

    var result = adapter.lookupTransfer(action, "PAYOUT", "tr_1", "po_1").orElseThrow();

    assertThat(result.status()).isEqualTo("SUCCESS");
    assertThat(last("GET", "/v1/payouts/po_1").connectedAccount()).isEqualTo("acct_hotel");
    assertThat(calls).noneMatch(call -> call.path().equals("/v1/payouts"));
  }

  /** The metadata is only what we wrote. What Stripe actually moved has to agree with it. */
  @ParameterizedTest
  @CsvSource({
    "RELEASE,/v1/transfers,\"amount\":25950,\"amount\":1",
    "RELEASE,/v1/transfers,\"currency\":\"usd\",\"currency\":\"jpy\"",
    "RELEASE,/v1/transfers,acct_hotel,acct_other",
    "RELEASE,/v1/transfers,ch_1,ch_other",
    "REVERSAL,/v1/transfers/tr_1/reversals,\"amount\":25950,\"amount\":1",
    "REVERSAL,/v1/transfers/tr_1/reversals,\"currency\":\"usd\",\"currency\":\"jpy\"",
    "REVERSAL,/v1/transfers/tr_1/reversals,tr_1\",tr_other\"",
    "PAYOUT,/v1/payouts,\"amount\":25950,\"amount\":1",
    "PAYOUT,/v1/payouts,\"currency\":\"usd\",\"currency\":\"jpy\""
  })
  void moneyThatDiffersFromWhatWasAuthorizedIsNeverRecordedAsDone(
      String operation, String path, String expected, String actual) {
    hotelHistory();
    hotelBalance(25950);
    var item =
        switch (operation) {
          case "RELEASE" -> transfer("tr_1", action);
          case "REVERSAL" -> reversal("trr_1");
          default -> payout("paid");
        };
    var wrong = item.replace(expected, actual);
    assertThat(wrong).isNotEqualTo(item);
    reply("GET " + path, 200, list(false, wrong));
    reply("POST " + path, 200, wrong);

    assertThatThrownBy(() -> found(operation)).isInstanceOf(IllegalStateException.class);
    var original = operation.equals("RELEASE") ? "pi_ok" : "tr_1";
    assertThatThrownBy(() -> adapter.settle(action, operation, original, "USD", 25950))
        .isInstanceOf(IllegalStateException.class);
  }

  @Test
  void aMissingOrAmbiguousTransferProvesNothing() {
    hotelCanReceive();
    for (var page :
        new String[] {
          list(false),
          list(false, transfer("tr_other", UUID.randomUUID())),
          list(false, transfer("tr_1", action), transfer("tr_2", action))
        }) {
      reply("GET /v1/transfers", 200, page);
      assertThat(adapter.lookupTransfer(action, "RELEASE", "pi_ok", null)).isEmpty();
    }
    reply("GET /v1/transfers", 500, "{\"error\":{\"type\":\"api_error\"}}");
    assertThatThrownBy(() -> adapter.lookupTransfer(action, "RELEASE", "pi_ok", null))
        .isInstanceOf(IllegalStateException.class);
    assertThat(calls).noneMatch(call -> call.method().equals("POST"));
  }

  @Test
  void completingAPendingPaymentConfirmsItWithAnApprovedTestCard() {
    reply("POST /v1/payment_intents/pi_3ds/confirm", 200, intent("pi_3ds", "succeeded", attempt));
    reply("GET /v1/payment_intents/pi_3ds", 200, intent("pi_3ds", "requires_action", attempt));

    var result = adapter.complete(attempt, "pi_3ds", "USD", 25950, false);

    var call = last("POST", "/v1/payment_intents/pi_3ds/confirm");
    assertThat(call.body()).contains("payment_method=pm_card_visa");
    assertThat(call.idempotencyKey()).isEqualTo("complete-" + attempt);
    assertThat(result.status()).isEqualTo("SUCCESS");
  }

  @Test
  void aCustomersCardIsMarkedSoNoTestCardCanReplaceIt() {
    reply("POST /v1/payment_intents", 200, intent("pi_card", "requires_action", attempt));

    adapter.capture(attempt, "ctoken_card1", "USD", 25950);

    assertThat(last("POST", "/v1/payment_intents").body()).contains("metadata[entry]=card");
  }

  @Test
  void completingACustomersCardPaymentNeverSubstitutesATestCard() {
    reply(
        "GET /v1/payment_intents/pi_card",
        200,
        intent("pi_card", "requires_action", attempt)
            .replace("\"metadata\":{", "\"metadata\":{\"entry\":\"card\","));

    var result = adapter.complete(attempt, "pi_card", "USD", 25950, false);

    assertThat(result.status()).isEqualTo("PENDING");
    assertThat(calls).noneMatch(call -> call.path().endsWith("/confirm"));
  }

  @Test
  void completingWithoutAKnownPaymentStaysPending() {
    assertThat(adapter.complete(attempt, null, "USD", 25950, false).status()).isEqualTo("PENDING");
  }

  @Test
  void startingPremiumCapturesWithAnApprovedTestCard() {
    reply("POST /v1/payment_intents", 200, intent("pi_prem", "succeeded", attempt));

    assertThat(adapter.complete(attempt, null, "USD", 10000, true).status()).isEqualTo("SUCCESS");
    assertThat(last("POST", "/v1/payment_intents").body()).contains("pm_card_visa");
  }

  @Test
  void captureTimeIsReadFromStripeNotFromTheCallback() {
    reply("GET /v1/payment_intents/pi_ok", 200, intent("pi_ok", "succeeded", attempt));

    assertThat(adapter.capturedAt(attempt, "pi_ok")).isEqualTo(Instant.ofEpochSecond(1797700000));
  }

  @Test
  void captureTimeIsUnknownForAnotherAttemptsPayment() {
    reply("GET /v1/payment_intents/pi_ok", 200, intent("pi_ok", "succeeded", UUID.randomUUID()));

    assertThat(adapter.capturedAt(attempt, "pi_ok")).isNull();
  }
}
