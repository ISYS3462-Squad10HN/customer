package io.roomscanner.customer.reviews.adapters.in.kafka;

import io.roomscanner.customer.reviews.application.PublicReviewFeed;
import io.roomscanner.customer.reviews.application.PublicReviewFeed.Status;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.header.Headers;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/** Candidate receiver for the agreed local feed. Registration requires an authorized route map. */
public final class PublicReviewFeedKafkaAdapter {
  public static final String REQUEST_TOPIC = "rs.pp.cp.public-reviews.request";
  public static final String REPLY_TOPIC = "rs.cp.pp.public-reviews.reply";
  private static final String UUID_FORMAT = "[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}";
  private final PublicReviewFeed feed;
  private final int maxReplyBytes;
  private final JsonMapper json =
      JsonMapper.builder()
          .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
          .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
          .build();

  public PublicReviewFeedKafkaAdapter(PublicReviewFeed feed, int maxReplyBytes) {
    this.feed = Objects.requireNonNull(feed);
    if (maxReplyBytes < 64) throw new IllegalArgumentException("Public reply limit is too small");
    this.maxReplyBytes = maxReplyBytes;
  }

  private record Request(UUID provider, String cursor, int limit, String correlation) {}

  public Optional<ProducerRecord<String, byte[]>> reply(ConsumerRecord<String, byte[]> record) {
    if (record == null || !REQUEST_TOPIC.equals(record.topic())) return Optional.empty();
    Request request;
    try {
      request = request(record);
    } catch (Exception invalid) {
      // The agreed reply union has no malformed-envelope status. Never route an invalid reply.
      return Optional.empty();
    }
    var result = feed.read(request.provider(), request.cursor(), request.limit());
    var value = json.createObjectNode().put("status", result.status().name());
    if (result.status() == Status.OK) {
      var items = value.putArray("items");
      for (var entry : result.items()) {
        var item =
            items
                .addObject()
                .put("alias", entry.alias())
                .put("overall", entry.overall())
                .put("createdAt", entry.createdAt());
        if (entry.comment() != null) item.put("comment", entry.comment());
        if (!entry.subratings().isEmpty()) {
          var scores = item.putObject("subratings");
          entry.subratings().forEach((category, score) -> scores.put(category, score.intValue()));
        }
        var presets = item.putArray("presetFeedback");
        entry
            .presetFeedback()
            .forEach(
                preset ->
                    presets
                        .addObject()
                        .put("subcategory", preset.subcategory())
                        .put("label", preset.label()));
      }
      if (result.nextCursor() == null) value.putNull("nextCursor");
      else value.put("nextCursor", result.nextCursor());
    }
    byte[] body = json.writeValueAsBytes(value);
    if (body.length > maxReplyBytes) {
      body =
          json.writeValueAsBytes(json.createObjectNode().put("status", Status.UNAVAILABLE.name()));
    }
    var reply = new ProducerRecord<>(REPLY_TOPIC, record.key(), body);
    reply.headers().add("correlationId", request.correlation().getBytes(StandardCharsets.UTF_8));
    return Optional.of(reply);
  }

  private Request request(ConsumerRecord<String, byte[]> record) throws Exception {
    var correlation = header(record.headers(), "correlationId");
    var key = header(record.headers(), "idempotencyKey");
    int keyLength = key.codePointCount(0, key.length());
    if (!correlation.matches(UUID_FORMAT)
        || keyLength < 16
        || keyLength > 128
        || !REPLY_TOPIC.equals(header(record.headers(), "replyTo"))) {
      throw new IllegalArgumentException();
    }
    OffsetDateTime.parse(header(record.headers(), "sentAt"));
    if (record.value() == null || record.value().length > 4096)
      throw new IllegalArgumentException();
    var body = json.readTree(decode(record.value()));
    if (!body.isObject() || !body.path("providerId").isString())
      throw new IllegalArgumentException();
    String id = body.path("providerId").asString();
    if (!id.matches(UUID_FORMAT) || !id.equals(record.key())) throw new IllegalArgumentException();
    var cursor = body.get("cursor");
    var limit = body.get("limit");
    if (body.size() != 1 + (cursor == null ? 0 : 1) + (limit == null ? 0 : 1)
        || (cursor != null && (!cursor.isString() || cursor.asString().isEmpty()))
        || (limit != null && (!limit.isIntegralNumber() || !limit.canConvertToInt()))) {
      throw new IllegalArgumentException();
    }
    int size = limit == null ? PublicReviewFeed.MAX_LIMIT : limit.asInt();
    if (size < 1 || size > PublicReviewFeed.MAX_LIMIT) throw new IllegalArgumentException();
    return new Request(
        UUID.fromString(id), cursor == null ? null : cursor.asString(), size, correlation);
  }

  private static String header(Headers headers, String name) throws Exception {
    var values = headers.headers(name).iterator();
    if (!values.hasNext()) throw new IllegalArgumentException();
    byte[] bytes = values.next().value();
    if (values.hasNext() || bytes == null || bytes.length > 512)
      throw new IllegalArgumentException();
    return decode(bytes);
  }

  private static String decode(byte[] value) throws java.nio.charset.CharacterCodingException {
    return StandardCharsets.UTF_8
        .newDecoder()
        .onMalformedInput(CodingErrorAction.REPORT)
        .onUnmappableCharacter(CodingErrorAction.REPORT)
        .decode(ByteBuffer.wrap(value))
        .toString();
  }
}
