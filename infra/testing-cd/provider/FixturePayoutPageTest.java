package io.roomscanner.customer.discovery.fixtures;

import static io.roomscanner.customer.discovery.fixtures.FixturePayoutAccountsTest.failure;
import static io.roomscanner.customer.discovery.fixtures.FixturePayoutAccountsTest.reply;
import static io.roomscanner.customer.discovery.fixtures.FixturePayoutAccountsTest.success;
import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.Duration;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** What the hotel owner sees, over real HTTP. */
class FixturePayoutPageTest {
  private static final String LINK = "https://connect.stripe.com/setup/s/single-use";
  private final List<ProducerRecord<String, byte[]>> sent = new ArrayList<>();
  private String answer;
  private FixturePayoutAccounts accounts;
  private FixturePayoutPage page;

  @BeforeEach
  void start() {
    accounts =
        new FixturePayoutAccounts(
            request -> {
              sent.add(request);
              if (answer != null) accounts.receive(reply(request, answer));
            },
            Clock.fixed(FixturePayoutAccountsTest.NOW, ZoneOffset.UTC),
            Duration.ofMillis(100));
    page = new FixturePayoutPage(accounts, 0);
    page.start();
  }

  @AfterEach
  void stop() {
    page.stop();
  }

  private HttpResponse<String> call(String method, String path, String form) throws Exception {
    var request =
        HttpRequest.newBuilder(URI.create("http://localhost:" + page.port() + path))
            .method(method, HttpRequest.BodyPublishers.ofString(form))
            .build();
    return HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
  }

  @ParameterizedTest
  @CsvSource({
    "NOT_STARTED, Set up payouts",
    "ACTION_REQUIRED, Continue setup",
    "IN_REVIEW,",
    "READY,",
    "RESTRICTED,"
  })
  void setupIsOfferedOnlyWhenItHelps(String state, String button) throws Exception {
    answer = success("GET_STATUS", state, null);
    for (var path : List.of("", "/return")) {
      var shown = call("GET", FixturePayoutPage.ROOT + path, "");
      assertThat(shown.statusCode()).isEqualTo(200);
      if (button == null) assertThat(shown.body()).doesNotContain("<button>");
      else assertThat(shown.body()).contains("<button>" + button + "</button>");
    }
  }

  @Test
  void aClickAndAnExpiredLinkBothOpenANewLinkAtOnce() throws Exception {
    answer = success("CREATE_SETUP_LINK", "ACTION_REQUIRED", LINK);
    for (var response :
        List.of(
            call("POST", FixturePayoutPage.ROOT, ""),
            call("GET", FixturePayoutPage.ROOT + "/refresh", ""))) {
      assertThat(response.statusCode()).isEqualTo(303);
      assertThat(response.headers().firstValue("Location")).contains(LINK);
      assertThat(response.headers().firstValue("Cache-Control")).contains("no-store");
      assertThat(response.headers().firstValue("Referrer-Policy")).contains("no-referrer");
      assertThat(response.body()).isEmpty();
    }
    assertThat(sent).hasSize(2);
  }

  @ParameterizedTest
  @CsvSource({
    "ERR_REQUEST_EXPIRED, That took too long, true",
    "ERR_PAYOUT_COUNTRY_UNSUPPORTED, not available in this country, false",
    "ERR_PAYOUT_PROVIDER_UNAVAILABLE, status is unavailable, true"
  })
  void aFailureSaysWhatToDoNext(String code, String text, boolean again) throws Exception {
    answer = failure("CREATE_SETUP_LINK", code);
    var shown = call("POST", FixturePayoutPage.ROOT, "case=late");
    assertThat(shown.statusCode()).isEqualTo(503);
    assertThat(shown.body()).contains(text);
    assertThat(shown.body().contains("<button>")).isEqualTo(again);
  }

  @Test
  void noAnswerNeverLooksLikeAStatus() throws Exception {
    var shown = call("GET", FixturePayoutPage.ROOT, "");
    assertThat(shown.statusCode()).isEqualTo(503);
    assertThat(shown.body())
        .contains("did not answer", "Never enter real personal or bank details");
  }

  @Test
  void testersCanRepeatARequestAndNothingElseIsServed() throws Exception {
    answer = success("CREATE_SETUP_LINK", "ACTION_REQUIRED", LINK);
    call("POST", FixturePayoutPage.ROOT, "case=repeated");
    assertThat(sent).hasSize(2);
    assertThat(call("GET", "/", "").statusCode()).isEqualTo(404);
    assertThat(call("DELETE", FixturePayoutPage.ROOT, "").statusCode()).isEqualTo(404);
  }
}
