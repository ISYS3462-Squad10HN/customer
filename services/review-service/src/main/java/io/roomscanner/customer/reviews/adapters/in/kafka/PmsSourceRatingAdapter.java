package io.roomscanner.customer.reviews.adapters.in.kafka;

import io.roomscanner.customer.reviews.application.ProviderRatingService;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerRecord;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Dormant Squad 10 PMS-API-17 record adapter for proposed PMS Part 5. An eventual listener must
 * authenticate the PMS principal and supply complete CP-owned review routes independently of PP
 * enrollment. This class does not register, subscribe to or publish on Kafka.
 */
public final class PmsSourceRatingAdapter {
  public static final String REQUEST_TOPIC = "pms.rating.summaries.request";
  public static final String REPLY_TOPIC = "pms.rating.summaries.response";
  private static final String SQUAD = "SQUAD-10";
  private static final String REQUEST_TYPE = "RatingSummariesRequest";
  private static final String REPLY_TYPE = "RatingSummaries";
  private static final int MAX_RECORD_BYTES = 64 * 1024;
  private static final Pattern UUID_FORMAT =
      Pattern.compile("[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}");

  private final ProviderRatingService localRatings;
  private final Clock clock;
  private final JsonMapper json =
      JsonMapper.builder()
          .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
          .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
          .build();

  public PmsSourceRatingAdapter(ProviderRatingService localRatings, Clock clock) {
    this.localRatings = Objects.requireNonNull(localRatings);
    this.clock = Objects.requireNonNull(clock);
  }

  public Optional<ProducerRecord<String, byte[]>> reply(ConsumerRecord<String, byte[]> record) {
    if (record == null
        || !REQUEST_TOPIC.equals(record.topic())
        || record.value() == null
        || record.value().length > MAX_RECORD_BYTES) {
      return Optional.empty();
    }
    JsonNode request;
    String correlation;
    try {
      request = json.readTree(decode(record.value()));
      correlation = requiredUuid(request.path("correlationId"));
      if (!validEnvelope(request, correlation, record.key())) return Optional.empty();
    } catch (RuntimeException | CharacterCodingException invalidEnvelope) {
      return Optional.empty();
    }
    List<String> providers;
    try {
      providers = providerIds(request.get("payload"));
    } catch (IllegalArgumentException invalidPayload) {
      return response(
          correlation,
          error(correlation, "INVALID_REQUEST", "Invalid rating summary request.", false));
    }
    ObjectNode value;
    try {
      value = summaries(correlation, providers);
    } catch (RuntimeException unavailable) {
      // Unknown or incomplete routing, a shard failure or a conflicting row is not a verified zero.
      value =
          error(
              correlation,
              "RATING_SOURCE_UNAVAILABLE",
              "Could not read complete local rating summaries.",
              true);
    }
    return response(correlation, value);
  }

  private ObjectNode summaries(String correlation, List<String> providers) {
    var canonical = providers.stream().map(id -> UUID.fromString(id).toString()).toList();
    var summaries = localRatings.statistics(canonical);
    if (summaries.size() != providers.size()) throw new IllegalStateException();
    String asOf = clock.instant().toString();
    var reply = responseEnvelope(correlation, asOf, "OK");
    var items = reply.putObject("payload").putArray("items");
    for (int i = 0; i < providers.size(); i++) {
      var summary = summaries.get(i);
      var overall = summary.overall();
      if (!canonical.get(i).equals(summary.providerId())
          || overall.count() < 0
          || (overall.count() == 0) != (overall.average() == null)) {
        throw new IllegalStateException();
      }
      var item = items.addObject().put("providerId", providers.get(i));
      if (overall.average() == null) item.putNull("overallAverage");
      else item.put("overallAverage", overall.average());
      item.put("reviewCount", overall.count()).put("asOf", asOf);
    }
    return reply;
  }

  private static boolean validEnvelope(JsonNode request, String correlation, String key) {
    if (!request.isObject()
        || request.size() != 10
        || !correlation.equals(key)
        || !isText(request.get("source"), "PMS")
        || !isText(request.get("squadCode"), SQUAD)
        || !isText(request.get("type"), REQUEST_TYPE)
        || !isText(request.get("replyTo"), REPLY_TOPIC)
        || !integer(request.get("version"), 1, 1)
        || !integer(request.get("attempt"), 1, 2)
        || !request.has("payload")
        || !request.path("sentAt").isString()) {
      return false;
    }
    requiredUuid(request.path("messageId"));
    return OffsetDateTime.parse(request.path("sentAt").asString())
        .getOffset()
        .equals(ZoneOffset.UTC);
  }

  private static List<String> providerIds(JsonNode payload) {
    if (payload == null || !payload.isObject() || payload.size() != 1) {
      throw new IllegalArgumentException();
    }
    var ids = payload.path("providerIds");
    if (!ids.isArray() || ids.isEmpty() || ids.size() > 100) throw new IllegalArgumentException();
    var result = new ArrayList<String>(ids.size());
    var seen = new HashSet<UUID>();
    for (var item : ids) {
      String provider = requiredUuid(item);
      UUID id = UUID.fromString(provider);
      if (!seen.add(id)) throw new IllegalArgumentException();
      result.add(provider);
    }
    return List.copyOf(result);
  }

  private ObjectNode error(String correlation, String code, String message, boolean retryable) {
    var reply = responseEnvelope(correlation, clock.instant().toString(), "ERROR");
    reply.putObject("error").put("code", code).put("message", message).put("retryable", retryable);
    return reply.putNull("payload");
  }

  private ObjectNode responseEnvelope(String correlation, String sentAt, String status) {
    return json.createObjectNode()
        .put("messageId", UUID.randomUUID().toString())
        .put("correlationId", correlation)
        .put("type", REPLY_TYPE)
        .put("version", 1)
        .put("source", "CP")
        .put("squadCode", SQUAD)
        .put("sentAt", sentAt)
        .put("status", status);
  }

  private Optional<ProducerRecord<String, byte[]>> response(String correlation, ObjectNode reply) {
    return Optional.of(
        new ProducerRecord<>(REPLY_TOPIC, correlation, json.writeValueAsBytes(reply)));
  }

  private static String requiredUuid(JsonNode value) {
    if (!value.isString() || !UUID_FORMAT.matcher(value.asString()).matches()) {
      throw new IllegalArgumentException();
    }
    return value.asString();
  }

  private static boolean isText(JsonNode value, String expected) {
    return value != null && value.isString() && expected.equals(value.asString());
  }

  private static boolean integer(JsonNode value, int minimum, int maximum) {
    return value != null
        && value.isIntegralNumber()
        && value.canConvertToInt()
        && value.asInt() >= minimum
        && value.asInt() <= maximum;
  }

  private static String decode(byte[] value) throws CharacterCodingException {
    return StandardCharsets.UTF_8
        .newDecoder()
        .onMalformedInput(CodingErrorAction.REPORT)
        .onUnmappableCharacter(CodingErrorAction.REPORT)
        .decode(ByteBuffer.wrap(value))
        .toString();
  }
}
