package io.roomscanner.customer.commerce.adapters.out;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.stripe.StripeClient;
import com.sun.net.httpserver.HttpServer;
import io.roomscanner.customer.commerce.application.HotelAccounts;
import io.roomscanner.customer.commerce.application.HotelAccounts.State;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Runs against a local stand-in for the Stripe API. Nothing leaves the machine. */
class StripeHotelAccountsTest {
  private static final String RETURN = "https://provider.example/payouts/return";
  private static final String REFRESH = "https://provider.example/payouts/expired";

  record Call(String route, String body, String idempotencyKey, String connectedAccount) {}

  private final UUID provider = UUID.randomUUID();
  private final UUID attempt = UUID.randomUUID();
  private final List<Call> calls = new ArrayList<>();
  private final Map<String, String[]> replies = new HashMap<>();
  private HttpServer server;
  private StripeHotelAccounts accounts;

  @BeforeEach
  void start() throws IOException {
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext(
        "/",
        exchange -> {
          try (exchange) {
            var request = exchange.getRequestURI();
            var route = exchange.getRequestMethod() + " " + request.getPath();
            calls.add(
                new Call(
                    route,
                    URLDecoder.decode(
                        new String(
                            exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8),
                        StandardCharsets.UTF_8),
                    exchange.getRequestHeaders().getFirst("Idempotency-Key"),
                    exchange.getRequestHeaders().getFirst("Stripe-Account")));
            boolean isLaterPage =
                request.getQuery() != null && request.getQuery().contains("page=next");
            boolean closed =
                request.getQuery() != null && request.getQuery().contains("closed=true");
            if (closed) route += "?closed";
            if (isLaterPage) route += "?next";
            var reply = replies.getOrDefault(route, new String[] {"500", "{}"});
            var bytes = reply[1].getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(Integer.parseInt(reply[0]), bytes.length);
            exchange.getResponseBody().write(bytes);
          }
        });
    server.start();
    reply("GET /v2/core/accounts?closed", 200, page("null"));
    accounts =
        new StripeHotelAccounts(
            StripeClient.builder()
                .setApiKey("sk_test_local")
                .setApiBase("http://127.0.0.1:" + server.getAddress().getPort())
                .setMaxNetworkRetries(0)
                .build(),
            RETURN,
            REFRESH);
  }

  @AfterEach
  void stop() {
    server.stop(0);
  }

  private void reply(String route, int status, String json) {
    replies.put(route, new String[] {String.valueOf(status), json});
  }

  private Call last(String route) {
    return calls.stream().filter(call -> call.route().equals(route)).toList().getLast();
  }

  private static String account(String id, UUID owner) {
    return """
        {"id":"%s","object":"v2.core.account","metadata":{"providerId":"%s"}}"""
        .formatted(id, owner);
  }

  private static String page(String next, String... items) {
    return "{\"data\":[" + String.join(",", items) + "],\"next_page_url\":" + next + "}";
  }

  @Test
  void theAccountBelongsToThePlatformAndIsCreatedUnderTheAttemptsKey() {
    reply("POST /v2/core/accounts", 200, account("acct_1", provider));

    assertThat(accounts.create(attempt, provider, "AU", "hotel-owner@example.com"))
        .isEqualTo("acct_1");

    var call = last("POST /v2/core/accounts");
    assertThat(call.idempotencyKey()).isEqualTo("payout-account-" + attempt);
    assertThat(call.body())
        .contains("\"contact_email\":\"hotel-owner@example.com\"", "\"country\":\"AU\"")
        .contains("\"losses_collector\":\"application\"", "\"fees_collector\":\"application\"")
        .contains("\"stripe_transfers\":{\"requested\":true}", provider.toString());
  }

  @Test
  void onlyADefinitiveAnswerCountsAsARefusalAndStripesTextIsNeverRepeated() {
    var body = "{\"error\":{\"type\":\"%s\",\"message\":\"hotel-owner@example.com is wrong\"}}";
    reply("POST /v2/core/accounts", 400, body.formatted("invalid_request_error"));
    assertThatThrownBy(() -> accounts.create(attempt, provider, "AU", "hotel-owner@example.com"))
        .isInstanceOf(HotelAccounts.Refused.class)
        .hasMessageNotContaining("example.com");

    for (var unknown : Map.of(400, "idempotency_error", 500, "api_error").entrySet()) {
      reply("POST /v2/core/accounts", unknown.getKey(), body.formatted(unknown.getValue()));
      assertThatThrownBy(() -> accounts.create(attempt, provider, "AU", "hotel-owner@example.com"))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageNotContaining("example.com")
          .hasNoCause();
    }
  }

  @Test
  void aLostAccountIsFoundOnlyInACompleteListWithOneMatch() {
    var other = account("acct_2", UUID.randomUUID());
    var next = "\"/v2/core/accounts?page=next\"";
    reply("GET /v2/core/accounts", 200, page(next, other));
    reply("GET /v2/core/accounts?next", 200, page("null", account("acct_1", provider)));
    assertThat(accounts.find(provider)).contains("acct_1");
    assertThat(accounts.find(UUID.randomUUID())).isEmpty();

    reply("GET /v2/core/accounts", 200, page(next, account("acct_3", provider)));
    assertThatThrownBy(() -> accounts.find(provider)).isInstanceOf(IllegalStateException.class);

    reply("GET /v2/core/accounts?next", 500, "{\"error\":{\"type\":\"api_error\"}}");
    assertThatThrownBy(() -> accounts.find(provider)).isInstanceOf(IllegalStateException.class);
  }

  @Test
  void aClosedAccountIsStillAMatchAndAnUnreadableClosedListIsNotAMiss() {
    reply("GET /v2/core/accounts", 200, page("null"));
    reply("GET /v2/core/accounts?closed", 200, page("null", account("acct_1", provider)));
    assertThat(accounts.find(provider)).contains("acct_1");

    reply("GET /v2/core/accounts", 200, page("null", account("acct_2", provider)));
    assertThatThrownBy(() -> accounts.find(provider)).isInstanceOf(IllegalStateException.class);

    reply("GET /v2/core/accounts", 200, page("null"));
    reply("GET /v2/core/accounts?closed", 500, "{}");
    assertThatThrownBy(() -> accounts.find(provider)).isInstanceOf(IllegalStateException.class);
  }

  @Test
  void stripesCountryListForThePlatformDecidesWhoCanBePaid() {
    reply("GET /v1/account", 200, "{\"id\":\"acct_p\",\"object\":\"account\",\"country\":\"AU\"}");
    reply(
        "GET /v1/country_specs/AU",
        200,
        "{\"id\":\"AU\",\"object\":\"country_spec\",\"supported_transfer_countries\":[\"AU\",\"US\"]}");

    assertThat(accounts.canPay("US")).isTrue();
    assertThat(accounts.canPay("JP")).isFalse();
    assertThat(accounts.canPay("KR")).isFalse();
  }

  private void capabilities(String transfers, String payouts, String more) {
    reply(
        "GET /v2/core/accounts/acct_1",
        200,
        """
        {"id":"acct_1","object":"v2.core.account","configuration":{"recipient":{"capabilities":
          {"stripe_balance":{"stripe_transfers":%s,"payouts":%s}}}}%s}"""
            .formatted(transfers, payouts, more));
  }

  private static String capability(String status, String resolution) {
    return """
        {"status":"%s","status_details":[{"code":"requirements_past_due","resolution":"%s"}]}"""
        .formatted(status, resolution);
  }

  private static final String ACTIVE = "{\"status\":\"active\",\"status_details\":[]}";

  @ParameterizedTest
  @CsvSource({
    "restricted,provide_info,ACTION_REQUIRED",
    "pending,no_action,IN_REVIEW",
    "restricted,contact_stripe,RESTRICTED",
    "restricted,no_resolution,RESTRICTED",
    "rejected,provide_info,RESTRICTED",
    "unsupported,provide_info,RESTRICTED"
  })
  void eitherCapabilityDecidesTheState(String status, String resolution, State expected) {
    var waiting = capability(status, resolution);
    capabilities(ACTIVE, waiting, "");
    assertThat(accounts.state("acct_1")).isEqualTo(expected);
    capabilities(waiting, ACTIVE, "");
    assertThat(accounts.state("acct_1")).isEqualTo(expected);
  }

  @Test
  void onlyAnAccountThatCanReceiveAndPayOutIsReady() {
    capabilities(ACTIVE, ACTIVE, "");
    assertThat(accounts.state("acct_1")).isEqualTo(State.READY);

    capabilities(ACTIVE, "null", "");
    assertThat(accounts.state("acct_1")).isEqualTo(State.IN_REVIEW);

    capabilities(
        "null", "null", ",\"requirements\":{\"entries\":[{\"awaiting_action_from\":\"user\"}]}");
    assertThat(accounts.state("acct_1")).isEqualTo(State.ACTION_REQUIRED);

    capabilities(ACTIVE, ACTIVE, ",\"closed\":true");
    assertThat(accounts.state("acct_1")).isEqualTo(State.RESTRICTED);

    reply("GET /v2/core/accounts/acct_1", 200, account("acct_1", provider));
    assertThatThrownBy(() -> accounts.state("acct_1")).isInstanceOf(IllegalStateException.class);
    reply("GET /v2/core/accounts/acct_1", 500, "{}");
    assertThatThrownBy(() -> accounts.state("acct_1")).isInstanceOf(IllegalStateException.class);
  }

  @Test
  void aSetupLinkKeepsStripesOwnExpiryAndLeadsBackToTheConfiguredPages() {
    reply("POST /v1/balance_settings", 200, "{\"object\":\"balance_settings\"}");
    reply(
        "POST /v2/core/account_links",
        200,
        """
        {"object":"v2.core.account_link","account":"acct_1","url":"https://connect.stripe.com/s/1",
         "expires_at":"2027-01-05T09:05:01.000Z"}""");

    var link = accounts.setupLink("acct_1");

    assertThat(link.url()).isEqualTo("https://connect.stripe.com/s/1");
    assertThat(link.expiresAt()).isEqualTo(Instant.parse("2027-01-05T09:05:01Z"));
    assertThat(last("POST /v2/core/account_links").body())
        .contains(RETURN, REFRESH, "\"account\":\"acct_1\"", "account_onboarding");
    var schedule = last("POST /v1/balance_settings");
    assertThat(schedule.body()).contains("payments[payouts][schedule][interval]=manual");
    assertThat(schedule.connectedAccount()).isEqualTo("acct_1");
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "http://provider.example/return", "https:///return", "not a url"})
  void aReturnPageThatIsNotHttpsStopsStartup(String wrong) {
    assertThatThrownBy(() -> new StripeHotelAccounts("sk_test_local", wrong, REFRESH))
        .isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(() -> new StripeHotelAccounts("sk_test_local", RETURN, wrong))
        .isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(() -> new StripeHotelAccounts("sk_live_local", RETURN, REFRESH))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void theDemoFixtureIsReadyOnceItsLinkWasOpened() {
    var demo = new FixtureHotelAccounts(Clock.systemUTC(), RETURN);
    var account = demo.create(attempt, provider, "AU", "hotel-owner@example.com");

    assertThat(account).matches("^acct_[A-Za-z0-9]+$");
    assertThat(demo.find(provider)).isEmpty();
    assertThat(demo.canPay("AU")).isTrue();
    assertThat(demo.canPay("KR")).isFalse();
    assertThat(demo.state(account)).isEqualTo(State.ACTION_REQUIRED);
    assertThat(demo.setupLink(account).url()).isEqualTo(RETURN);
    assertThat(demo.state(account)).isEqualTo(State.READY);
  }
}
