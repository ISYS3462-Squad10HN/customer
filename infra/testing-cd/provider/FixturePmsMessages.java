package io.roomscanner.customer.discovery.fixtures;

import io.roomscanner.customer.discovery.application.SharedCatalogue;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The message envelope that every PMS operation shares (PMS Part 1, section 4). */
final class FixturePmsMessages {
  static final JsonMapper JSON = new JsonMapper();

  private FixturePmsMessages() {}

  static JsonNode read(ConsumerRecord<String, byte[]> request) {
    try {
      return request.value() == null ? JSON.missingNode() : JSON.readTree(request.value());
    } catch (JacksonException malformed) {
      return JSON.missingNode();
    }
  }

  static boolean isRequest(JsonNode envelope, String type, String replyTo) {
    return envelope.path("type").asString("").equals(type)
        && envelope.path("version").asInt(0) == 1
        && envelope.path("source").asString("").equals("CP")
        && envelope.path("squadCode").asString("").equals(SharedCatalogue.REQUESTER)
        && envelope.path("replyTo").asString("").equals(replyTo)
        && !envelope.path("correlationId").asString("").isBlank();
  }

  static String responseTopic(String requestTopic) {
    return requestTopic.replaceFirst("request$", "response");
  }

  static Map<String, Object> envelope(String type, String correlationId) {
    var envelope = new LinkedHashMap<String, Object>();
    envelope.put("messageId", UUID.randomUUID());
    envelope.put("correlationId", correlationId);
    envelope.put("type", type);
    envelope.put("version", 1);
    envelope.put("source", "PMS");
    envelope.put("squadCode", SharedCatalogue.REQUESTER);
    envelope.put("sentAt", Instant.now().toString());
    return envelope;
  }

  static Map<String, Object> error(String code, boolean isRetryable) {
    var error = new LinkedHashMap<String, Object>();
    error.put("code", code);
    error.put("message", "The synthetic PMS refused this request.");
    error.put("retryable", isRetryable);
    return error;
  }
}
