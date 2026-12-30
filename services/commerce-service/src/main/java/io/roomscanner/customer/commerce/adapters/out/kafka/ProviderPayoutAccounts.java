package io.roomscanner.customer.commerce.adapters.out.kafka;

import static java.nio.charset.StandardCharsets.UTF_8;

import io.roomscanner.customer.commerce.application.HotelAccounts.SetupLink;
import io.roomscanner.customer.commerce.application.HotelAccounts.State;
import io.roomscanner.customer.commerce.application.PayoutAccountService;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeoutException;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.core.KafkaTemplate;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Answers the Provider Portal's payout account requests (API contract PR 52).
 *
 * <p>A request carries an email and a reply can carry a setup link, so neither is ever logged, and
 * nothing goes to a dead-letter topic. A lost reply is asked for again.
 */
class ProviderPayoutAccounts {
  static final String REQUEST = "rs.pp.cp.payout-account.request";
  static final String REPLY = "rs.cp.pp.payout-account.reply";
  private static final String SET_UP = "CREATE_SETUP_LINK";
  private static final String STATUS = "GET_STATUS";
  private static final Duration LINK_REQUEST_LIMIT = Duration.ofSeconds(60);
  private static final Logger LOG = LoggerFactory.getLogger(ProviderPayoutAccounts.class);
  private final KafkaTemplate<String, byte[]> kafka;
  private final PayoutAccountService accounts;
  private final Clock clock;
  private final JsonMapper json = new JsonMapper();

  ProviderPayoutAccounts(
      KafkaTemplate<String, byte[]> kafka, PayoutAccountService accounts, Clock clock) {
    this.kafka = kafka;
    this.accounts = accounts;
    this.clock = clock;
  }

  /** {@code partnerId} is the provider ID exactly as the partner wrote it, for the reply. */
  private record Request(
      String action,
      UUID providerId,
      String partnerId,
      String countryCode,
      String contactEmail,
      Instant sentAt) {}

  private record Failure(String errorCode, String message) {}

  private static final Failure EXPIRED =
      new Failure("ERR_REQUEST_EXPIRED", "The request is too old. Ask the provider to try again.");
  private static final Failure UNSUPPORTED =
      new Failure("ERR_PAYOUT_COUNTRY_UNSUPPORTED", "Payouts are not available in this country.");
  private static final Failure UNAVAILABLE =
      new Failure(
          "ERR_PAYOUT_PROVIDER_UNAVAILABLE", "The payout status is unavailable. Try again later.");

  /**
   * Takes one request at a time, because each waits for Stripe. A long batch would get this
   * consumer evicted and hold up the booking replies that share its group.
   */
  @KafkaListener(
      topics = REQUEST,
      groupId = "cp-commerce",
      containerFactory = "providerPayoutRequests",
      properties = "max.poll.records=1")
  void receive(ConsumerRecord<String, byte[]> message) throws InterruptedException {
    var correlationId = ProviderMessages.correlationId(message);
    var request = correlationId == null ? null : read(message);
    if (request == null) {
      LOG.warn("Unusable payout account request dropped, correlation {}", correlationId);
      return;
    }
    var reply =
        new ProducerRecord<>(
            REPLY, request.partnerId(), json.writeValueAsBytes(answer(request, correlationId)));
    reply.headers().add("correlationId", message.headers().lastHeader("correlationId").value());
    try {
      ProviderMessages.send(kafka, reply);
    } catch (TimeoutException unanswered) {
      LOG.warn("Payout account reply not delivered, correlation {}", correlationId);
    }
  }

  private Map<String, Object> answer(Request request, UUID correlationId) {
    try {
      if (STATUS.equals(request.action()))
        return success(request, accounts.state(request.providerId()), null);
      if (request.sentAt().isBefore(clock.instant().minus(LINK_REQUEST_LIMIT)))
        return failure(request, EXPIRED);
      var setup =
          accounts.setUp(request.providerId(), request.countryCode(), request.contactEmail());
      return success(request, setup.state(), setup.link());
    } catch (PayoutAccountService.UnsupportedCountry unsupported) {
      return failure(request, UNSUPPORTED);
    } catch (RuntimeException unavailable) {
      LOG.warn(
          "Payout account unavailable, correlation {}, cause {}",
          correlationId,
          unavailable.getClass().getSimpleName());
      return failure(request, UNAVAILABLE);
    }
  }

  private Map<String, Object> success(Request request, State state, SetupLink link) {
    var body = reply("SUCCESS", request);
    body.put(
        "payoutAccount", Map.of("state", state.name(), "checkedAt", clock.instant().toString()));
    if (link != null)
      body.put("setupLink", Map.of("url", link.url(), "expiresAt", link.expiresAt().toString()));
    body.put("error", null);
    return body;
  }

  private static Map<String, Object> failure(Request request, Failure failure) {
    var body = reply("FAILURE", request);
    body.put("payoutAccount", null);
    body.put("error", Map.of("errorCode", failure.errorCode(), "message", failure.message()));
    return body;
  }

  private static Map<String, Object> reply(String status, Request request) {
    var body = new LinkedHashMap<String, Object>();
    body.put("status", status);
    body.put("action", request.action());
    body.put("providerId", request.partnerId());
    return body;
  }

  /** The agreed request, or null. The schema is closed, so any other field makes it unusable. */
  private Request read(ConsumerRecord<String, byte[]> message) {
    try {
      var body = json.readTree(message.value());
      var action = text(body, "action");
      var fields =
          SET_UP.equals(action)
              ? Set.of("action", "providerId", "countryCode", "contactEmail")
              : Set.of("action", "providerId");
      if (!SET_UP.equals(action) && !STATUS.equals(action)
          || !Set.copyOf(body.propertyNames()).equals(fields)
          || !REPLY.equals(header(message, "replyTo"))) return null;
      var request =
          new Request(
              action,
              publicId(text(body, "providerId")),
              text(body, "providerId"),
              text(body, "countryCode"),
              text(body, "contactEmail"),
              Instant.parse(header(message, "sentAt")));
      return SET_UP.equals(action) && !hasPayee(request) ? null : request;
    } catch (JacksonException | IllegalArgumentException | DateTimeParseException malformed) {
      return null;
    }
  }

  /**
   * Bookings store the provider's public UUID. An account under another key would never be paid.
   */
  private static UUID publicId(String providerId) {
    var id = UUID.fromString(providerId);
    if (!id.toString().equalsIgnoreCase(providerId))
      throw new IllegalArgumentException("Not a complete UUID");
    return id;
  }

  private static boolean hasPayee(Request request) {
    return request.countryCode().matches("[A-Z]{2}")
        && request.contactEmail().length() <= 254
        && request.contactEmail().matches("[^\\s@]+@[^\\s@]+");
  }

  private static String text(JsonNode body, String field) {
    var value = body.path(field);
    return value.isString() ? value.stringValue() : "";
  }

  private static String header(ConsumerRecord<String, byte[]> message, String name) {
    var header = message.headers().lastHeader(name);
    return header == null || header.value() == null ? "" : new String(header.value(), UTF_8);
  }
}
