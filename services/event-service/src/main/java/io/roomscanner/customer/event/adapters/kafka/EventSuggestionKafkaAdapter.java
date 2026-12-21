package io.roomscanner.customer.event.adapters.kafka;

import static java.nio.charset.StandardCharsets.UTF_8;

import io.roomscanner.customer.event.application.ProviderSuggestionExchange;
import io.roomscanner.customer.event.application.ProviderSuggestionExchange.ReplyPayload;
import io.roomscanner.customer.event.application.ProviderSuggestionExchange.Request;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.util.Objects;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerRecord;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * CP-owned event suggestion topics. Binding to a broker requires the durable Jobs implementation.
 */
public final class EventSuggestionKafkaAdapter {
  public static final String REQUEST_TOPIC = "rs.cp.pp.event-suggestion.request";
  public static final String REPLY_TOPIC = "rs.pp.cp.event-suggestion.reply";

  private final ProviderSuggestionExchange exchange;
  private final JsonMapper json =
      JsonMapper.builder()
          .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
          .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
          .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
          .build();

  public EventSuggestionKafkaAdapter(ProviderSuggestionExchange exchange) {
    this.exchange = Objects.requireNonNull(exchange);
  }

  public ProducerRecord<String, byte[]> outbound(Request request) {
    if (!REPLY_TOPIC.equals(request.replyTo())) {
      throw new IllegalArgumentException("Unexpected suggestion reply topic");
    }
    var record =
        new ProducerRecord<>(
            REQUEST_TOPIC,
            request.payload().favoriteId(),
            json.writeValueAsBytes(request.payload()));
    record
        .headers()
        .add("correlationId", request.correlationId().toString().getBytes(UTF_8))
        .add("idempotencyKey", request.idempotencyKey().getBytes(UTF_8))
        .add("replyTo", REPLY_TOPIC.getBytes(UTF_8))
        .add("sentAt", request.sentAt().toString().getBytes(UTF_8));
    return record;
  }

  /** Let transient entitlement and storage failures reach the listener for redelivery. */
  public boolean accept(ConsumerRecord<String, byte[]> record) {
    if (!REPLY_TOPIC.equals(record.topic()) || record.value() == null) return false;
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
      for (var provider : root.path("topProviders")) {
        var rating = provider.path("overallRating");
        if (!strings(provider, "providerId", "accommodationProviderName", "name", "type")
            || (provider.hasNonNull("logoUrl") && !provider.path("logoUrl").isString())
            || !(rating.isNull() || rating.isNumber())
            || !provider.path("pricePerNight").isNumber()
            || (provider.has("availableRooms")
                && !provider.path("availableRooms").isIntegralNumber())) {
          return false;
        }
      }
      payload = json.treeToValue(root, ReplyPayload.class);
    } catch (IllegalArgumentException | JacksonException | CharacterCodingException malformed) {
      return false;
    }
    return payload.favoriteId().equals(record.key()) && exchange.accept(correlation, payload);
  }

  private static boolean strings(JsonNode object, String... fields) {
    for (String field : fields) {
      if (!object.path(field).isString()) return false;
    }
    return true;
  }
}
