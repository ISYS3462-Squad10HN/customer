package io.roomscanner.customer.notification.adapters.in;

import io.roomscanner.customer.notification.adapters.out.NotificationStore;
import io.roomscanner.customer.notification.application.Delivery.Intent;
import io.roomscanner.customer.notification.application.Delivery.Kind;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.kafka.annotation.KafkaListener;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/** Notices that Commerce decided. Broker permissions let only Commerce write this topic. */
public final class NoticeReceiver {
  static final String TOPIC = "roomscanner.cp.commerce.notice";
  private static final Set<Kind> COMMERCE_KINDS =
      Set.of(
          Kind.BOOKING_CONFIRMED,
          Kind.BOOKING_CANCELLED,
          Kind.REFUND_COMPLETED,
          Kind.MEMBERSHIP_EXPIRED);

  private final NotificationStore store;
  private final JsonMapper json =
      JsonMapper.builder().enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES).build();

  public NoticeReceiver(NotificationStore store) {
    this.store = store;
  }

  private record Notice(int version, UUID intentId, UUID recipient, Kind kind, UUID bookingId) {}

  @KafkaListener(
      topics = TOPIC,
      groupId = "roomscanner.cp.notification.notice",
      containerFactory = "notices")
  public void receive(byte[] message) {
    var notice = read(message);
    if (notice == null
        || notice.version() != 1
        || notice.intentId() == null
        || notice.recipient() == null
        || notice.kind() == null
        || !COMMERCE_KINDS.contains(notice.kind()))
      throw new IllegalArgumentException("Not a Commerce notice");
    store.accept(
        new Intent(
            notice.recipient(),
            notice.intentId(),
            notice.kind(),
            notice.bookingId(),
            null,
            List.of()));
  }

  private Notice read(byte[] message) {
    try {
      return json.readValue(message, Notice.class);
    } catch (JacksonException malformed) {
      // The parser's message quotes the input, so it is not passed on.
      throw new IllegalArgumentException("Malformed notice");
    }
  }
}
