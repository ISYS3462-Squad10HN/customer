package io.roomscanner.customer.discovery.fixtures;

import static java.nio.charset.StandardCharsets.UTF_8;

import java.net.URI;
import java.time.Clock;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerRecord;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Asks CP for one synthetic provider's payout account, as the Provider Portal does.
 *
 * <p>The provider never changes, so a sandbox never gets a second account from here. A setup link
 * opens personal details: it is handed to the waiting page once and never logged or kept.
 */
final class FixturePayoutAccounts {
  static final String REQUEST = "rs.pp.cp.payout-account.request";
  static final String REPLY = "rs.cp.pp.payout-account.reply";
  static final UUID PROVIDER = UUID.fromString("0194e08c-8a21-7bd0-8c15-1e33cb4d1011");
  private static final String COUNTRY = "AU";
  private static final String EMAIL = "hotel-owner@example.com";
  private static final String SET_UP = "CREATE_SETUP_LINK";
  private static final String STATUS = "GET_STATUS";
  private static final Set<String> STATES =
      Set.of("NOT_STARTED", "ACTION_REQUIRED", "IN_REVIEW", "READY", "RESTRICTED");

  private static final Set<String> ERRORS =
      Set.of(
          "ERR_REQUEST_EXPIRED",
          "ERR_PAYOUT_COUNTRY_UNSUPPORTED",
          "ERR_PAYOUT_PROVIDER_UNAVAILABLE");
  private static final Set<String> FIELDS =
      Set.of("status", "action", "providerId", "payoutAccount", "error");
  private static final Set<String> FIELDS_WITH_LINK =
      Set.of("status", "action", "providerId", "payoutAccount", "error", "setupLink");

  /** CP refuses a link request older than 60 seconds. */
  private static final Duration TOO_OLD = Duration.ofSeconds(90);

  private static final JsonMapper JSON = new JsonMapper();

  /** What a tester can make go wrong. */
  enum Case {
    NORMAL,
    /** The request reaches CP too late, so CP must not create a link. */
    LATE,
    /** The same request arrives twice. */
    REPEATED
  }

  /** CP's answer. A failure has only an error code. */
  record Answer(String state, URI link, String error) {
    /** Keeps the link out of any log. */
    @Override
    public String toString() {
      return "Answer[state=" + state + ", error=" + error + "]";
    }
  }

  static final Answer NO_ANSWER = new Answer(null, null, "NO_ANSWER");

  private record Waiting(String action, CompletableFuture<Answer> answer) {}

  private final Map<String, Waiting> waiting = new ConcurrentHashMap<>();
  private final Consumer<ProducerRecord<String, byte[]>> send;
  private final Clock clock;
  private final Duration limit;

  FixturePayoutAccounts(
      Consumer<ProducerRecord<String, byte[]>> send, Clock clock, Duration limit) {
    this.send = send;
    this.clock = clock;
    this.limit = limit;
  }

  Answer status() {
    return ask(STATUS, Case.NORMAL);
  }

  Answer setUp(Case test) {
    return ask(SET_UP, test);
  }

  private Answer ask(String action, Case test) {
    // One limit for the sends and the answer together.
    var end = System.nanoTime() + limit.toNanos();
    var correlation = UUID.randomUUID().toString();
    var request =
        request(
            action,
            correlation,
            test == Case.LATE ? clock.instant().minus(TOO_OLD) : clock.instant());
    var answer = new CompletableFuture<Answer>();
    waiting.put(correlation, new Waiting(action, answer));
    try {
      send(request, end);
      if (test == Case.REPEATED) send(request, end);
      try {
        return answer.get(end - limit.toNanos() / 2 - System.nanoTime(), TimeUnit.NANOSECONDS);
      } catch (TimeoutException lost) {
        // A retry is the same request: same correlation, idempotency key and time.
        send(request, end);
        return answer.get(end - System.nanoTime(), TimeUnit.NANOSECONDS);
      }
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      return NO_ANSWER;
    } catch (TimeoutException | ExecutionException unanswered) {
      return NO_ANSWER;
    } finally {
      waiting.remove(correlation);
    }
  }

  /** Kafka can block a send for a minute, so another thread does it. */
  private void send(ProducerRecord<String, byte[]> request, long end)
      throws InterruptedException, ExecutionException, TimeoutException {
    CompletableFuture.runAsync(() -> send.accept(request), Thread::startVirtualThread)
        .get(end - System.nanoTime(), TimeUnit.NANOSECONDS);
  }

  private static ProducerRecord<String, byte[]> request(
      String action, String correlation, Instant sentAt) {
    var body = new LinkedHashMap<String, Object>();
    body.put("action", action);
    body.put("providerId", PROVIDER.toString());
    if (SET_UP.equals(action)) {
      body.put("countryCode", COUNTRY);
      body.put("contactEmail", EMAIL);
    }
    var request = new ProducerRecord<>(REQUEST, PROVIDER.toString(), JSON.writeValueAsBytes(body));
    Map.of(
            "correlationId",
            correlation,
            "idempotencyKey",
            "payout-" + correlation,
            "replyTo",
            REPLY,
            "sentAt",
            sentAt.toString())
        .forEach((name, value) -> request.headers().add(name, value.getBytes(UTF_8)));
    return request;
  }

  /** Uses the first answer to a request that is still waiting and drops every other one. */
  void receive(ConsumerRecord<String, byte[]> reply) {
    var header = reply.headers().lastHeader("correlationId");
    if (header == null || header.value() == null) return;
    var request = waiting.get(new String(header.value(), UTF_8));
    if (request == null) return;
    var answer = read(reply.value(), request.action());
    if (answer != null) request.answer().complete(answer);
  }

  /** The agreed answer to this request, or null. The contract allows no other field. */
  private Answer read(byte[] value, String action) {
    try {
      var body = JSON.readTree(value);
      var account = body.path("payoutAccount");
      var error = body.path("error");
      if (!action.equals(text(body, "action"))
          || !PROVIDER.toString().equals(text(body, "providerId"))) return null;
      var link = body.path("setupLink");
      if ("FAILURE".equals(text(body, "status"))) {
        var code = text(error, "errorCode");
        boolean isAgreed =
            hasOnly(body, FIELDS)
                && account.isNull()
                && hasOnly(error, Set.of("errorCode", "message"))
                && error.path("message").isString()
                && ERRORS.contains(code);
        return isAgreed ? new Answer(null, null, code) : null;
      }
      var state = text(account, "state");
      if (!"SUCCESS".equals(text(body, "status"))
          || !error.isNull()
          || !hasOnly(account, Set.of("state", "checkedAt"))
          || !STATES.contains(state)) return null;
      OffsetDateTime.parse(text(account, "checkedAt"));
      if (!SET_UP.equals(action))
        return hasOnly(body, FIELDS) ? new Answer(state, null, null) : null;
      if (!hasOnly(body, FIELDS_WITH_LINK) || !hasOnly(link, Set.of("url", "expiresAt")))
        return null;
      var url = URI.create(text(link, "url"));
      var expiresAt = OffsetDateTime.parse(text(link, "expiresAt")).toInstant();
      return "https".equals(url.getScheme())
              && url.getHost() != null
              && expiresAt.isAfter(clock.instant())
          ? new Answer(state, url, null)
          : null;
    } catch (JacksonException | IllegalArgumentException | DateTimeException unusable) {
      return null;
    }
  }

  private static boolean hasOnly(JsonNode node, Set<String> fields) {
    return node.isObject() && Set.copyOf(node.propertyNames()).equals(fields);
  }

  private static String text(JsonNode body, String field) {
    var value = body.path(field);
    return value.isString() ? value.stringValue() : "";
  }
}
