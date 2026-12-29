package io.roomscanner.customer.discovery.fixtures;

import static java.nio.charset.StandardCharsets.UTF_8;

import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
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
    var correlation = UUID.randomUUID().toString();
    var request =
        request(
            action,
            correlation,
            test == Case.LATE ? clock.instant().minus(TOO_OLD) : clock.instant());
    var answer = new CompletableFuture<Answer>();
    waiting.put(correlation, new Waiting(action, answer));
    try {
      send.accept(request);
      if (test == Case.REPEATED) send.accept(request);
      var half = limit.dividedBy(2).toMillis();
      try {
        return answer.get(half, TimeUnit.MILLISECONDS);
      } catch (TimeoutException lost) {
        // A retry is the same request: same correlation, idempotency key and time.
        send.accept(request);
        return answer.get(half, TimeUnit.MILLISECONDS);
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

  /** The agreed answer to this request, or null. */
  private static Answer read(byte[] value, String action) {
    try {
      var body = JSON.readTree(value);
      if (!action.equals(text(body, "action"))
          || !PROVIDER.toString().equals(text(body, "providerId"))) return null;
      var link = body.path("setupLink");
      if ("FAILURE".equals(text(body, "status"))) {
        var error = text(body.path("error"), "errorCode");
        return error.isEmpty() || !link.isMissingNode() ? null : new Answer(null, null, error);
      }
      var state = text(body.path("payoutAccount"), "state");
      if (!"SUCCESS".equals(text(body, "status"))
          || !STATES.contains(state)
          || SET_UP.equals(action) == link.isMissingNode()) return null;
      if (link.isMissingNode()) return new Answer(state, null, null);
      var url = URI.create(text(link, "url"));
      return "https".equals(url.getScheme()) && url.getHost() != null
          ? new Answer(state, url, null)
          : null;
    } catch (JacksonException | IllegalArgumentException unusable) {
      return null;
    }
  }

  private static String text(JsonNode body, String field) {
    var value = body.path(field);
    return value.isString() ? value.stringValue() : "";
  }
}
