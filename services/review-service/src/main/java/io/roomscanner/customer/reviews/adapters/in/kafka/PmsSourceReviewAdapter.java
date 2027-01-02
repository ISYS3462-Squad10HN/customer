package io.roomscanner.customer.reviews.adapters.in.kafka;

import io.roomscanner.customer.reviews.application.PmsSourceReviewFeed;
import io.roomscanner.customer.reviews.application.PmsSourceReviewFeed.Item;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerRecord;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.json.JsonWriteFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Dormant Part 5 response adapter. The future listener must authenticate the PMS broker principal.
 */
public final class PmsSourceReviewAdapter {
  public static final String REQUEST_TOPIC = "pms.rating.reviews.request";
  public static final String REPLY_TOPIC = "pms.rating.reviews.response";
  private static final String SQUAD = "SQUAD-10";
  private static final int MAX_LIMIT = 10;
  private static final int MAX_REQUEST_BYTES = 64 * 1024;
  // Leave room below Kafka's default record limit for framing.
  static final int MAX_REPLY_BYTES = 900 * 1024;
  private static final Pattern UUID_FORMAT =
      Pattern.compile("[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}");
  private static final String CURSOR_BUDGET = new UUID(0, 0).toString();

  private final PmsSourceReviewFeed feed;
  private final Clock clock;
  private final JsonMapper json =
      JsonMapper.builder()
          .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
          .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
          .enable(JsonWriteFeature.COMBINE_UNICODE_SURROGATES_IN_UTF8)
          .disable(JsonWriteFeature.ESCAPE_NON_ASCII, JsonWriteFeature.ESCAPE_FORWARD_SLASHES)
          .build();

  public PmsSourceReviewAdapter(PmsSourceReviewFeed feed, Clock clock) {
    this.feed = Objects.requireNonNull(feed);
    this.clock = Objects.requireNonNull(clock);
  }

  public Optional<ProducerRecord<String, byte[]>> reply(ConsumerRecord<String, byte[]> record) {
    if (record == null
        || !REQUEST_TOPIC.equals(record.topic())
        || !uuid(record.key())
        || record.value() == null
        || record.value().length > MAX_REQUEST_BYTES) {
      return Optional.empty();
    }
    JsonNode envelope;
    try {
      envelope = json.readTree(decode(record.value()));
      if (!validEnvelope(envelope)) return Optional.empty();
    } catch (RuntimeException | CharacterCodingException invalidEnvelope) {
      return Optional.empty();
    }
    String correlation = envelope.path("correlationId").asString();
    String key = record.key();
    var payload = envelope.get("payload");
    // Never send on a record key that disagrees with an otherwise valid provider ID.
    if (payload != null
        && uuid(payload.path("providerId").asString())
        && !key.equals(payload.path("providerId").asString())) return Optional.empty();

    Query query;
    try {
      query = query(payload);
    } catch (IllegalArgumentException invalid) {
      return response(key, error(correlation, "INVALID_REQUEST", "Invalid review request.", false));
    }
    try {
      var header = responseEnvelope(correlation, "OK");
      int finalBytes = json.writeValueAsBytes(page(header.deepCopy(), List.of(), null)).length;
      int continuingBytes =
          json.writeValueAsBytes(page(header.deepCopy(), List.of(), CURSOR_BUDGET)).length;
      var result =
          feed.read(
              query.provider(),
              query.cursor(),
              query.limit(),
              (items, moreRows) -> fittingPrefix(items, moreRows, finalBytes, continuingBytes));
      return switch (result.status()) {
        case OK -> {
          var value = page(header, result.items(), result.nextCursor());
          byte[] bytes = json.writeValueAsBytes(value);
          if (bytes.length > MAX_REPLY_BYTES) yield response(key, unavailable(correlation));
          yield Optional.of(new ProducerRecord<>(REPLY_TOPIC, key, bytes));
        }
        case INVALID_CURSOR ->
            response(key, error(correlation, "INVALID_CURSOR", "Unknown review cursor.", false));
        case FORBIDDEN, UNAVAILABLE -> response(key, unavailable(correlation));
      };
    } catch (RuntimeException sourceUnavailable) {
      // Never include source exception, review text, cursor or shard details in an error.
      return response(key, unavailable(correlation));
    }
  }

  private static boolean validEnvelope(JsonNode body) {
    return body.isObject()
        && body.size() == 10
        && uuid(body.path("messageId").asString())
        && uuid(body.path("correlationId").asString())
        && text(body, "source", "PMS")
        && text(body, "squadCode", SQUAD)
        && text(body, "type", "ReviewsRequest")
        && text(body, "replyTo", REPLY_TOPIC)
        && integer(body.path("version"), 1, 1)
        && integer(body.path("attempt"), 1, 2)
        && body.has("payload")
        && body.path("sentAt").isString()
        && OffsetDateTime.parse(body.path("sentAt").asString()).getOffset().equals(ZoneOffset.UTC);
  }

  private record Query(UUID provider, String cursor, int limit) {}

  private static Query query(JsonNode payload) {
    if (payload == null || !payload.isObject()) throw new IllegalArgumentException();
    var provider = payload.path("providerId");
    var cursor = payload.get("cursor");
    var limit = payload.get("limit");
    if (!provider.isString()
        || !uuid(provider.asString())
        || payload.size() != 1 + (cursor == null ? 0 : 1) + (limit == null ? 0 : 1)
        || (cursor != null && !cursor.isString())
        || (limit != null && !integer(limit, 1, MAX_LIMIT))) throw new IllegalArgumentException();
    return new Query(
        UUID.fromString(provider.asString()),
        cursor == null ? null : cursor.asString(),
        limit == null ? MAX_LIMIT : limit.asInt());
  }

  private int fittingPrefix(
      List<Item> items, boolean moreRows, int finalBytes, int continuingBytes) {
    int fitting = 0;
    long itemBytes = 0;
    for (int i = 0; i < items.size(); i++) {
      if (i != 0) itemBytes++; // JSON comma
      itemBytes += json.writeValueAsBytes(publicItem(items.get(i))).length;
      int overhead = moreRows || i + 1 < items.size() ? continuingBytes : finalBytes;
      if (itemBytes + overhead <= MAX_REPLY_BYTES) fitting = i + 1;
    }
    return fitting;
  }

  private ObjectNode page(ObjectNode envelope, List<Item> items, String cursor) {
    var payload = envelope.putObject("payload");
    var array = payload.putArray("items");
    items.forEach(item -> array.add(publicItem(item)));
    if (cursor == null) payload.putNull("nextCursor");
    else payload.put("nextCursor", cursor);
    return envelope;
  }

  private ObjectNode publicItem(Item item) {
    var value =
        json.createObjectNode()
            .put("reviewId", item.reviewId().toString())
            .put("overall", item.overall())
            .put("reviewerName", "Anonymous")
            .put("createdAt", item.createdAt().toString())
            .put("updatedAt", item.updatedAt().toString());
    if (item.comment() == null) value.putNull("comment");
    else value.put("comment", item.comment());
    if (item.subcategoryScores().isEmpty()) value.putNull("subcategoryScores");
    else {
      var scores = value.putObject("subcategoryScores");
      item.subcategoryScores()
          .forEach((category, score) -> scores.put(category.name(), score.intValue()));
    }
    var feedback = value.putArray("presetFeedback");
    item.presetFeedback()
        .forEach(
            option ->
                feedback
                    .addObject()
                    .put("subcategory", option.subcategory().name())
                    .put("label", option.label()));
    return value;
  }

  private ObjectNode unavailable(String correlation) {
    return error(
        correlation, "RATING_SOURCE_UNAVAILABLE", "Could not read complete public reviews.", true);
  }

  private ObjectNode error(String correlation, String code, String message, boolean retryable) {
    var reply = responseEnvelope(correlation, "ERROR");
    reply.putObject("error").put("code", code).put("message", message).put("retryable", retryable);
    return reply.putNull("payload");
  }

  private ObjectNode responseEnvelope(String correlation, String status) {
    return json.createObjectNode()
        .put("messageId", UUID.randomUUID().toString())
        .put("correlationId", correlation)
        .put("type", "PublicReviewPage")
        .put("version", 1)
        .put("source", "CP")
        .put("squadCode", SQUAD)
        .put("sentAt", clock.instant().toString())
        .put("status", status);
  }

  private Optional<ProducerRecord<String, byte[]>> response(String key, ObjectNode reply) {
    return Optional.of(new ProducerRecord<>(REPLY_TOPIC, key, json.writeValueAsBytes(reply)));
  }

  private static boolean uuid(String value) {
    return value != null && UUID_FORMAT.matcher(value).matches();
  }

  private static boolean text(JsonNode node, String field, String value) {
    var member = node.path(field);
    return member.isString() && value.equals(member.asString());
  }

  private static boolean integer(JsonNode value, int min, int max) {
    return value.isIntegralNumber()
        && value.canConvertToInt()
        && value.asInt() >= min
        && value.asInt() <= max;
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
