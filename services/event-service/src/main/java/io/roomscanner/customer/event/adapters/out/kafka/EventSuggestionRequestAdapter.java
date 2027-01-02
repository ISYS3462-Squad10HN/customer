package io.roomscanner.customer.event.adapters.out.kafka;

import static io.roomscanner.customer.event.application.ProviderSuggestionExchange.REPLY_TOPIC;
import static java.nio.charset.StandardCharsets.UTF_8;

import io.roomscanner.customer.event.adapters.out.markets.RegisteredMarketDirectory;
import io.roomscanner.customer.event.application.ProviderSuggestionExchange.Request;
import org.apache.kafka.clients.producer.ProducerRecord;
import tools.jackson.databind.json.JsonMapper;

public final class EventSuggestionRequestAdapter {
  public static final String REQUEST_TOPIC = "rs.cp.pp.event-suggestion.request";
  private final JsonMapper json = JsonMapper.builder().build();

  public ProducerRecord<String, byte[]> outbound(Request request) {
    if (!REPLY_TOPIC.equals(request.replyTo())) {
      throw new IllegalArgumentException("Unexpected suggestion reply topic");
    }
    var payload = request.payload();
    if (!RegisteredMarketDirectory.localDestination(
        payload.eventCity(), payload.eventCountry(), payload.eventCityCode())) {
      throw new IllegalArgumentException("No local provider route for event market");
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
}
