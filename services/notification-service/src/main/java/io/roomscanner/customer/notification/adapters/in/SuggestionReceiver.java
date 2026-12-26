package io.roomscanner.customer.notification.adapters.in;

import io.roomscanner.customer.notification.adapters.out.NotificationStore;
import io.roomscanner.customer.notification.application.Delivery.*;
import java.util.List;
import java.util.UUID;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.MapperFeature;
import tools.jackson.databind.json.JsonMapper;

/** Bind only to authenticated Event traffic. Partner replies must never reach this port. */
public final class SuggestionReceiver {
  public interface EventSource {
    /** Check the authenticated peer for this invocation, never a field supplied by the message. */
    boolean authenticated();
  }

  private final EventSource source;
  private final NotificationStore store;
  private final JsonMapper json =
      JsonMapper.builder()
          .enable(
              DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES,
              DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
              DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY)
          .disable(
              MapperFeature.ALLOW_COERCION_OF_SCALARS,
              MapperFeature.ACCEPT_CASE_INSENSITIVE_PROPERTIES)
          .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
          .build();

  public SuggestionReceiver(NotificationStore store, EventSource source) {
    this.source = source;
    this.store = store;
  }

  private record Message(
      int version, UUID intentId, UUID recipient, Event event, List<Provider> topProviders) {}

  public boolean accept(byte[] bytes) {
    if (!source.authenticated())
      throw new SecurityException("Event service authentication required");
    Intent intent;
    try {
      var tree = json.readTree(bytes);
      var message = json.treeToValue(tree, Message.class);
      if (message.version() != 1) throw new IllegalArgumentException();
      intent =
          new Intent(
              message.recipient(),
              message.intentId(),
              Kind.EVENT_ROOMS_SUGGESTED,
              null,
              message.event(),
              message.topProviders());
    } catch (RuntimeException invalid) {
      throw new IllegalArgumentException("Invalid event suggestion intent");
    }
    return store.accept(intent).isPresent();
  }
}
