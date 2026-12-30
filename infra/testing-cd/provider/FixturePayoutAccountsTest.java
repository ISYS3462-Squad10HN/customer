package io.roomscanner.customer.discovery.fixtures;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.locks.LockSupport;
import java.util.function.BiConsumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;

/** The Provider Portal's side of API contract PR 52, checked against its published examples. */
class FixturePayoutAccountsTest {
  static final Instant NOW = Instant.parse("2027-01-05T09:00:00Z");
  private static final String LINK = "https://setup.example.com/single-use-link";
  private final List<ProducerRecord<String, byte[]>> sent = new ArrayList<>();
  private BiConsumer<FixturePayoutAccounts, ProducerRecord<String, byte[]>> cp =
      (pp, request) -> {};
  private final FixturePayoutAccounts accounts =
      new FixturePayoutAccounts(
          this::deliver, Clock.fixed(NOW, ZoneOffset.UTC), Duration.ofMillis(100));

  private void deliver(ProducerRecord<String, byte[]> request) {
    sent.add(request);
    cp.accept(accounts, request);
  }

  static String success(String action, String state, String link) {
    return """
        {"status":"SUCCESS","action":"%s","providerId":"%s",
        "payoutAccount":{"state":"%s","checkedAt":"2027-01-05T09:00:01Z"},%s"error":null}"""
        .formatted(
            action,
            FixturePayoutAccounts.PROVIDER,
            state,
            link == null
                ? ""
                : "\"setupLink\":{\"url\":\"%s\",\"expiresAt\":\"2027-01-05T09:05:01Z\"},"
                    .formatted(link));
  }

  static String failure(String action, String code) {
    return """
        {"status":"FAILURE","action":"%s","providerId":"%s","payoutAccount":null,
        "error":{"errorCode":"%s","message":"Try again later."}}"""
        .formatted(action, FixturePayoutAccounts.PROVIDER, code);
  }

  static ConsumerRecord<String, byte[]> reply(ProducerRecord<String, byte[]> request, String body) {
    var reply =
        new ConsumerRecord<>(
            FixturePayoutAccounts.REPLY, 0, 0, request.key(), body.getBytes(UTF_8));
    reply.headers().add(request.headers().lastHeader("correlationId"));
    return reply;
  }

  private static String header(ProducerRecord<String, byte[]> request, String name) {
    return new String(request.headers().lastHeader(name).value(), UTF_8);
  }

  @Test
  void asksForALinkWithExactlyTheAgreedFields() {
    cp =
        (pp, request) ->
            pp.receive(reply(request, success("CREATE_SETUP_LINK", "ACTION_REQUIRED", LINK)));
    var answer = accounts.setUp(FixturePayoutAccounts.Case.NORMAL);
    assertThat(answer.link()).isEqualTo(URI.create(LINK));
    assertThat(answer.toString()).doesNotContain("setup.example.com");

    var request = sent.getFirst();
    assertThat(sent).hasSize(1);
    assertThat(request.topic()).isEqualTo("rs.pp.cp.payout-account.request");
    assertThat(request.key()).isEqualTo(FixturePayoutAccounts.PROVIDER.toString());
    assertThat(header(request, "replyTo")).isEqualTo("rs.cp.pp.payout-account.reply");
    assertThat(header(request, "sentAt")).isEqualTo("2027-01-05T09:00:00Z");
    assertThat(header(request, "idempotencyKey")).hasSizeBetween(16, 64);
    var body = new JsonMapper().readTree(request.value());
    assertThat(body.propertyNames())
        .containsExactlyInAnyOrder("action", "providerId", "countryCode", "contactEmail");
    assertThat(body.path("countryCode").asString()).isEqualTo("AU");
  }

  @ParameterizedTest
  @ValueSource(strings = {"NOT_STARTED", "ACTION_REQUIRED", "IN_REVIEW", "READY", "RESTRICTED"})
  void aStatusRequestNamesOnlyTheProvider(String state) {
    cp = (pp, request) -> pp.receive(reply(request, success("GET_STATUS", state, null)));
    assertThat(accounts.status().state()).isEqualTo(state);
    assertThat(new JsonMapper().readTree(sent.getFirst().value()).propertyNames())
        .containsExactlyInAnyOrder("action", "providerId");
  }

  @Test
  void aLostAnswerIsAskedForAgainWithTheSameRequest() {
    cp =
        (pp, request) -> {
          if (sent.size() == 2) pp.receive(reply(request, success("GET_STATUS", "READY", null)));
        };
    assertThat(accounts.status().state()).isEqualTo("READY");
    assertThat(sent).hasSize(2);
    assertThat(sent.get(1)).isSameAs(sent.get(0));
  }

  @Test
  void aNewClickIsANewRequest() {
    accounts.setUp(FixturePayoutAccounts.Case.NORMAL);
    accounts.setUp(FixturePayoutAccounts.Case.NORMAL);
    assertThat(sent.stream().map(request -> header(request, "correlationId")).distinct())
        .hasSize(2);
    assertThat(sent.stream().map(request -> header(request, "idempotencyKey")).distinct())
        .hasSize(2);
  }

  @Test
  void testersCanSendARequestLateOrTwice() {
    cp =
        (pp, request) ->
            pp.receive(reply(request, failure("CREATE_SETUP_LINK", "ERR_REQUEST_EXPIRED")));
    assertThat(accounts.setUp(FixturePayoutAccounts.Case.LATE).error())
        .isEqualTo("ERR_REQUEST_EXPIRED");
    assertThat(Instant.parse(header(sent.getFirst(), "sentAt"))).isBefore(NOW.minusSeconds(60));
    sent.clear();
    accounts.setUp(FixturePayoutAccounts.Case.REPEATED);
    assertThat(sent).hasSize(2);
  }

  @Test
  void onlyTheFirstAnswerCounts() {
    cp =
        (pp, request) -> {
          pp.receive(reply(request, success("CREATE_SETUP_LINK", "ACTION_REQUIRED", LINK)));
          pp.receive(reply(request, success("CREATE_SETUP_LINK", "ACTION_REQUIRED", LINK + "-2")));
        };
    assertThat(accounts.setUp(FixturePayoutAccounts.Case.REPEATED).link())
        .isEqualTo(URI.create(LINK));
  }

  @Test
  void anAnswerThatDoesNotFitTheRequestIsDropped() {
    var other = "0194e08c-8a21-7bd0-8c15-1e33cb4d9999";
    var good = success("CREATE_SETUP_LINK", "ACTION_REQUIRED", LINK);
    for (var body :
        List.of(
            "not json",
            "null",
            success("GET_STATUS", "READY", null),
            success("CREATE_SETUP_LINK", "ACTION_REQUIRED", null),
            success("CREATE_SETUP_LINK", "ACTION_REQUIRED", "http://setup.example.com/a"),
            success("CREATE_SETUP_LINK", "ACTION_REQUIRED", "javascript:alert(1)"),
            success("CREATE_SETUP_LINK", "SOMETHING_ELSE", LINK),
            failure("CREATE_SETUP_LINK", ""),
            good.replace(FixturePayoutAccounts.PROVIDER.toString(), other))) {
      cp = (pp, request) -> pp.receive(reply(request, body));
      assertThat(accounts.setUp(FixturePayoutAccounts.Case.NORMAL))
          .as(body)
          .isEqualTo(FixturePayoutAccounts.NO_ANSWER);
    }
  }

  /** Both payloads of the contract are closed, and every date must be real. */
  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      quoteCharacter = '`',
      value = {
        "CREATE_SETUP_LINK|2027-01-05T09:05:01Z|2027-01-05T08:59:59Z",
        "CREATE_SETUP_LINK|2027-01-05T09:05:01Z|2027-01-05T09:00:00Z",
        "CREATE_SETUP_LINK|2027-01-05T09:05:01Z|soon",
        "CREATE_SETUP_LINK|,\"expiresAt\":\"2027-01-05T09:05:01Z\"|``",
        "CREATE_SETUP_LINK|\"expiresAt\"|\"note\":1,\"expiresAt\"",
        "GET_STATUS|2027-01-05T09:00:01Z|yesterday",
        "GET_STATUS|,\"checkedAt\":\"2027-01-05T09:00:01Z\"|``",
        "GET_STATUS|\"checkedAt\"|\"id\":\"acct_example\",\"checkedAt\"",
        "GET_STATUS|\"error\":null|\"error\":{}",
        "GET_STATUS|\"error\":null|\"other\":null",
        "GET_STATUS|\"error\":null|\"error\":null,\"contactEmail\":\"a@example.com\""
      })
  void aSuccessOutsideTheContractIsDropped(String action, String valid, String wrong) {
    var good = success(action, "ACTION_REQUIRED", action.equals("CREATE_SETUP_LINK") ? LINK : null);
    assertThat(answerTo(action, good).state()).isEqualTo("ACTION_REQUIRED");
    assertThat(good).contains(valid);
    assertThat(answerTo(action, good.replace(valid, wrong)))
        .isEqualTo(FixturePayoutAccounts.NO_ANSWER);
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      quoteCharacter = '`',
      value = {
        "ERR_REQUEST_EXPIRED|ERR_OTHER",
        "\"payoutAccount\":null|\"payoutAccount\":{}",
        "\"payoutAccount\":null,|``",
        ",\"message\":\"Try again later.\"|``",
        "\"message\"|\"detail\":\"raw\",\"message\""
      })
  void aFailureOutsideTheContractIsDropped(String valid, String wrong) {
    var good = failure("GET_STATUS", "ERR_REQUEST_EXPIRED");
    assertThat(answerTo("GET_STATUS", good).error()).isEqualTo("ERR_REQUEST_EXPIRED");
    assertThat(good).contains(valid);
    assertThat(answerTo("GET_STATUS", good.replace(valid, wrong)))
        .isEqualTo(FixturePayoutAccounts.NO_ANSWER);
  }

  private FixturePayoutAccounts.Answer answerTo(String action, String body) {
    cp = (pp, request) -> pp.receive(reply(request, body));
    return action.equals("GET_STATUS")
        ? accounts.status()
        : accounts.setUp(FixturePayoutAccounts.Case.NORMAL);
  }

  @Test
  void aBrokerFailureIsNoAnswer() {
    cp =
        (pp, request) -> {
          throw new IllegalStateException("no broker");
        };
    assertThat(accounts.status()).isEqualTo(FixturePayoutAccounts.NO_ANSWER);
  }

  @Test
  void aBlockedSendEndsAtTheLimit() {
    var never = new CountDownLatch(1);
    cp =
        (pp, request) -> {
          try {
            never.await();
          } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
          }
        };
    assertTimeoutPreemptively(
        Duration.ofSeconds(5),
        () -> assertThat(accounts.status()).isEqualTo(FixturePayoutAccounts.NO_ANSWER));
  }

  @Test
  void slowSendsShareTheOneLimit() {
    var limit = Duration.ofSeconds(1);
    var slow =
        new FixturePayoutAccounts(
            request -> LockSupport.parkNanos(Duration.ofMillis(900).toNanos()),
            Clock.fixed(NOW, ZoneOffset.UTC),
            limit);
    var start = System.nanoTime();
    assertThat(slow.setUp(FixturePayoutAccounts.Case.REPEATED))
        .isEqualTo(FixturePayoutAccounts.NO_ANSWER);
    // Two sends alone would take 1.8 seconds.
    assertThat(Duration.ofNanos(System.nanoTime() - start))
        .isBetween(limit, Duration.ofMillis(1600));
  }

  @Test
  void anAnswerNobodyWaitsForIsDropped() {
    assertThat(accounts.status()).isEqualTo(FixturePayoutAccounts.NO_ANSWER);
    accounts.receive(reply(sent.getFirst(), success("GET_STATUS", "READY", null)));
    accounts.receive(new ConsumerRecord<>(FixturePayoutAccounts.REPLY, 0, 0, "key", new byte[0]));
    cp = (pp, request) -> pp.receive(reply(request, success("GET_STATUS", "IN_REVIEW", null)));
    assertThat(accounts.status().state()).isEqualTo("IN_REVIEW");
  }
}
