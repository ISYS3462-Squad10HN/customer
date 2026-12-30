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
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.springframework.kafka.requestreply.ReplyingKafkaTemplate;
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

  /**
   * The customer waits at most {@link #PATIENCE} for everything together. Kafka's own calls can
   * block for longer than they are told to, so they run on another thread.
   */
  @Override
  public Optional<PremiumPeriod> find(UUID customerId) {
    long deadline = System.nanoTime() + PATIENCE.toNanos();
    var question = new FutureTask<>(() -> ask(customerId, deadline));
    Thread.ofVirtual().name("premium-question").start(question);
    try {
      var period = question.get(left(deadline).toNanos(), TimeUnit.NANOSECONDS);
      // A finished answer is returned even when this thread wakes up too late.
      left(deadline);
      return period;
    } catch (InterruptedException stopping) {
      Thread.currentThread().interrupt();
      throw new EntitlementUnavailable();
    } catch (ExecutionException | TimeoutException uncertain) {
      throw new EntitlementUnavailable();
    } finally {
      question.cancel(true);
    }
  }

  private Optional<PremiumPeriod> ask(UUID customerId, long deadline) throws Exception {
    // An answer sent before this instance listens would be missed.
    if (!kafka.waitForAssignment(left(deadline))) throw new EntitlementUnavailable();
    // A random key keeps the customer ID out of the Kafka client's failure logs.
    var question =
        new ProducerRecord<>(
            REQUEST,
            UUID.randomUUID().toString(),
            json.writeValueAsBytes(Map.of("version", 1, "customerId", customerId)));
    var reply = kafka.sendAndReceive(question, left(deadline));
    var answer = reply.get(left(deadline).toNanos(), TimeUnit.NANOSECONDS);
    return period(customerId, json.readValue(answer.value(), Answer.class));
  }

  private static Duration left(long deadline) {
    long nanos = deadline - System.nanoTime();
    if (nanos <= 0) throw new EntitlementUnavailable();
    return Duration.ofNanos(nanos);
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
