package io.roomscanner.customer.event.adapters.in.kafka;

import static java.nio.charset.StandardCharsets.UTF_8;

import io.roomscanner.customer.event.application.ProviderSuggestionExchange;
import io.roomscanner.customer.event.application.ProviderSuggestionExchange.ReplyPayload;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.Objects;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * CP-owned event suggestion topics. Binding to a broker requires the durable Jobs implementation.
 */
public final class EventSuggestionReplyAdapter {

  private final java.util.function.BiPredicate<UUID, ReplyPayload> receive;
  private final JsonMapper json =
      JsonMapper.builder()
          .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
          .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
          .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
          .build();

  public EventSuggestionReplyAdapter(ProviderSuggestionExchange exchange) {
    this(exchange::accept);
  }

  EventSuggestionReplyAdapter(java.util.function.BiPredicate<UUID, ReplyPayload> receive) {
    this.receive = Objects.requireNonNull(receive);
  }

  /** Let transient entitlement and storage failures reach the listener for redelivery. */
  public boolean accept(ConsumerRecord<String, byte[]> record) {
    if (!ProviderSuggestionExchange.REPLY_TOPIC.equals(record.topic()) || record.value() == null)
      return false;
    var headers = record.headers().headers("correlationId").iterator();
    if (!headers.hasNext()) return false;
    byte[] bytes = headers.next().value();
    if (headers.hasNext() || bytes == null || bytes.length != 36) return false;

    UUID correlation;
    ReplyPayload payload;
    try {
      String id = new String(bytes, UTF_8);
      correlation = UUID.fromString(id);
      if (!correlation.toString().equalsIgnoreCase(id)) return false;
      String body = UTF_8.newDecoder().decode(ByteBuffer.wrap(record.value())).toString();
      var root = json.readTree(body);
      if (!root.path("topProviders").isArray()
          || !strings(
              root,
              "favoriteId",
              "eventId",
              "eventCity",
              "eventCountry",
              "eventCityCode",
              "status",
              "publishedAt")) return false;
      String timestamp = root.path("publishedAt").asString();
      // Require seconds and a zone before Jackson can interpret a numeric string as epoch time.
      if (!timestamp.matches(
          "[0-9]{4}-[0-9]{2}-[0-9]{2}[Tt][0-9]{2}:[0-9]{2}:[0-9]{2}(?:[.][0-9]+)?(?:[Zz]|[+-][0-9]{2}:[0-9]{2})"))
        return false;
      OffsetDateTime.parse(timestamp);
      for (var provider : root.path("topProviders")) {
        var rating = provider.path("overallRating");
        if (!strings(provider, "providerId", "accommodationProviderName", "name", "type")
            || (provider.hasNonNull("logoUrl") && !provider.path("logoUrl").isString())
            || !(rating.isNull() || rating.isNumber())
            || !provider.path("pricePerNight").isNumber()
            || (provider.has("availableRooms")
                && !validRoomCount(provider.path("availableRooms")))) {
          return false;
        }
      }
      payload = json.treeToValue(root, ReplyPayload.class);
    } catch (IllegalArgumentException
        | JacksonException
        | CharacterCodingException
        | DateTimeParseException malformed) {
      return false;
    }
    return payload.favoriteId().equals(record.key()) && receive.test(correlation, payload);
  }

  private static boolean validRoomCount(JsonNode value) {
    if (!value.isNumber()) return false;
    try {
      return value.decimalValue().intValueExact() >= 0;
    } catch (ArithmeticException fractionalOrOutOfRange) {
      return false;
    }
  }

  private static boolean strings(JsonNode object, String... fields) {
    for (String field : fields) {
      if (!object.path(field).isString()) return false;
    }
    return true;
  }
}
