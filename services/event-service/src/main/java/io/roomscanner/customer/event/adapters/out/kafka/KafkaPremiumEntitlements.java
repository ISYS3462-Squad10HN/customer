package io.roomscanner.customer.event.adapters.out.kafka;

import io.roomscanner.customer.event.application.EventFavouriteService.EntitlementUnavailable;
import io.roomscanner.customer.event.application.EventFavouriteService.PremiumEntitlements;
import io.roomscanner.customer.event.application.EventFavouriteService.PremiumPeriod;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.springframework.kafka.KafkaException;
import org.springframework.kafka.requestreply.ReplyingKafkaTemplate;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/** Asks Commerce for the customer's Premium period. No certain answer means unavailable. */
final class KafkaPremiumEntitlements implements PremiumEntitlements {
  static final String REQUEST = "roomscanner.cp.event.entitlement.request";
  static final String REPLY = "roomscanner.cp.commerce.entitlement.reply";
  static final Duration PATIENCE = Duration.ofSeconds(3);

  private final ReplyingKafkaTemplate<String, byte[], byte[]> kafka;
  private final JsonMapper json =
      JsonMapper.builder().enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES).build();

  KafkaPremiumEntitlements(ReplyingKafkaTemplate<String, byte[], byte[]> kafka) {
    this.kafka = kafka;
  }

  private record Answer(int version, UUID customerId, Instant startsAt, Instant validUntil) {}

  @Override
  public Optional<PremiumPeriod> find(UUID customerId) {
    long deadline = System.nanoTime() + PATIENCE.toNanos();
    try {
      // An answer sent before this instance listens would be missed.
      if (!kafka.waitForAssignment(PATIENCE)) throw new EntitlementUnavailable();
      // A random key keeps the customer ID out of the Kafka client's failure logs.
      var question =
          new ProducerRecord<>(
              REQUEST,
              UUID.randomUUID().toString(),
              json.writeValueAsBytes(Map.of("version", 1, "customerId", customerId)));
      var reply = kafka.sendAndReceive(question, PATIENCE);
      // Joining and sending already used part of the customer's 3 seconds.
      var answer = reply.get(deadline - System.nanoTime(), TimeUnit.NANOSECONDS);
      return period(customerId, json.readValue(answer.value(), Answer.class));
    } catch (InterruptedException stopping) {
      Thread.currentThread().interrupt();
      throw new EntitlementUnavailable();
    } catch (ExecutionException
        | TimeoutException
        | KafkaException
        | JacksonException
        | IllegalArgumentException
        | IllegalStateException uncertain) {
      throw new EntitlementUnavailable();
    }
  }

  private static Optional<PremiumPeriod> period(UUID customerId, Answer answer) {
    if (answer == null || answer.version() != 1 || !customerId.equals(answer.customerId()))
      throw new EntitlementUnavailable();
    if (answer.startsAt() == null && answer.validUntil() == null) return Optional.empty();
    if (answer.startsAt() == null
        || answer.validUntil() == null
        || !answer.startsAt().isBefore(answer.validUntil())) throw new EntitlementUnavailable();
    return Optional.of(new PremiumPeriod(answer.startsAt(), answer.validUntil()));
  }
}
