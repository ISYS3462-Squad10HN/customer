package io.roomscanner.customer.commerce.adapters.out.kafka;

import static java.nio.charset.StandardCharsets.UTF_8;

import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.LongSupplier;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.springframework.kafka.KafkaException;
import org.springframework.kafka.core.KafkaTemplate;

/** The message envelope agreed with the Provider Portal (API contract 2.0.0-draft.1). */
final class ProviderMessages {
  static final String SQUAD = "SQUAD-10";
  static final String QUOTE = "booking-quote";
  static final String CREATE = "booking-create";
  static final String STATUS = "booking-status";
  static final String CANCEL = "booking-cancel";
  static final String QUOTE_REPLY = "rs.pp.cp.booking-quote.reply";
  static final String CREATE_REPLY = "rs.pp.cp.booking-create.reply";
  static final String STATUS_REPLY = "rs.pp.cp.booking-status.reply";
  static final String CANCEL_REPLY = "rs.pp.cp.booking-cancel.reply";
  static final String OUTCOME = "rs.pp.cp.booking-outcome";
  static final String SETTLEMENT = "rs.cp.pp.payment-settlement";

  /** The producer gives up after 1.8 seconds, so this only guards against a stuck client. */
  private static final long SEND_LIMIT_MILLIS = 2000;

  private final KafkaTemplate<String, byte[]> kafka;

  ProviderMessages(KafkaTemplate<String, byte[]> kafka) {
    this.kafka = kafka;
  }

  /** Repeating the same correlation ID, order and body repeats the same message. */
  void request(String exchange, String orderId, UUID correlationId, Instant sentAt, byte[] body)
      throws TimeoutException, InterruptedException {
    send(requestMessage(exchange, orderId, correlationId, sentAt, body));
  }

  /**
   * Quote requests share the caller's attempt deadline, including producer metadata and ack wait.
   */
  void quoteRequest(
      String orderId,
      UUID correlationId,
      Instant sentAt,
      byte[] body,
      long deadline,
      LongSupplier clock)
      throws TimeoutException, InterruptedException {
    try {
      long remaining = deadline - clock.getAsLong();
      if (remaining <= 0) throw new TimeoutException("Quote deadline elapsed");
      var ack = kafka.send(requestMessage(QUOTE, orderId, correlationId, sentAt, body));
      remaining = deadline - clock.getAsLong();
      if (remaining <= 0) throw new TimeoutException("Quote deadline elapsed");
      ack.get(remaining, TimeUnit.NANOSECONDS);
    } catch (ExecutionException | KafkaException | org.apache.kafka.common.KafkaException failure) {
      throw new TimeoutException("The broker did not acknowledge the quote");
    }
  }

  private static ProducerRecord<String, byte[]> requestMessage(
      String exchange, String orderId, UUID correlationId, Instant sentAt, byte[] body) {
    var message = new ProducerRecord<>("rs.cp.pp." + exchange + ".request", orderId, body);
    // A quote is confirmed by replaying it later, so its key is the order, not this one exchange.
    var idempotencyKey = exchange.equals(QUOTE) ? orderId : correlationId.toString();
    message
        .headers()
        .add("correlationId", correlationId.toString().getBytes(UTF_8))
        .add("idempotencyKey", idempotencyKey.getBytes(UTF_8))
        .add("replyTo", ("rs.pp.cp." + exchange + ".reply").getBytes(UTF_8))
        .add("sentAt", sentAt.toString().getBytes(UTF_8));
    return message;
  }

  void event(String topic, String orderId, UUID eventId, Instant occurredAt, byte[] body)
      throws TimeoutException, InterruptedException {
    var message = new ProducerRecord<>(topic, orderId, body);
    message
        .headers()
        .add("eventId", eventId.toString().getBytes(UTF_8))
        .add("occurredAt", occurredAt.toString().getBytes(UTF_8));
    send(message);
  }

  private void send(ProducerRecord<String, byte[]> message)
      throws TimeoutException, InterruptedException {
    send(kafka, message);
  }

  /** Returns once the broker has the message. */
  static void send(KafkaTemplate<String, byte[]> kafka, ProducerRecord<String, byte[]> message)
      throws TimeoutException, InterruptedException {
    try {
      kafka.send(message).get(SEND_LIMIT_MILLIS, TimeUnit.MILLISECONDS);
    } catch (ExecutionException | KafkaException | org.apache.kafka.common.KafkaException failure) {
      throw new TimeoutException("The broker did not acknowledge " + message.topic());
    }
  }

  /** The request this reply answers, or null when the header is missing, repeated or malformed. */
  static UUID correlationId(ConsumerRecord<String, byte[]> reply) {
    var headers = reply.headers().headers("correlationId").iterator();
    if (!headers.hasNext()) return null;
    var value = headers.next().value();
    if (value == null || headers.hasNext()) return null;
    try {
      return UUID.fromString(new String(value, UTF_8));
    } catch (IllegalArgumentException malformed) {
      return null;
    }
  }
}
