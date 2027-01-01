package io.roomscanner.customer.commerce.adapters.out.kafka;

import io.roomscanner.customer.commerce.application.PremiumMembershipService;
import java.time.Clock;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.UUID;
import java.util.concurrent.TimeoutException;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.KafkaHeaders;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * Tells the Event Service whether a customer has Premium now. Without a certain answer it stays
 * silent, and the Event Service then refuses access.
 */
class EntitlementReplies {
  private static final Logger LOG = LoggerFactory.getLogger(EntitlementReplies.class);
  static final String REQUEST = "roomscanner.cp.event.entitlement.request";
  static final String REPLY = "roomscanner.cp.commerce.entitlement.reply";

  /** The asker waits 3 seconds. The rest allows for clocks that differ between servers. */
  private static final Duration TOO_OLD = Duration.ofSeconds(30);

  private final PremiumMembershipService memberships;
  private final KafkaTemplate<String, byte[]> kafka;
  private final Clock clock;
  private final JsonMapper json =
      JsonMapper.builder().enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES).build();

  EntitlementReplies(
      PremiumMembershipService memberships, KafkaTemplate<String, byte[]> kafka, Clock clock) {
    this.memberships = memberships;
    this.kafka = kafka;
    this.clock = clock;
  }

  private record Question(int version, UUID customerId) {}

  @KafkaListener(
      topics = REQUEST,
      groupId = "roomscanner.cp.commerce.entitlement",
      containerFactory = "entitlementQuestions")
  void answer(ConsumerRecord<String, byte[]> request) throws InterruptedException {
    if (request.timestamp() < clock.instant().minus(TOO_OLD).toEpochMilli()) return;
    var correlation = request.headers().lastHeader(KafkaHeaders.CORRELATION_ID);
    var question = read(request.value());
    if (correlation == null
        || question == null
        || question.version() != 1
        || question.customerId() == null) {
      LOG.warn("Ignored an invalid Premium question at offset {}.", request.offset());
      return;
    }
    try {
      var reply =
          new ProducerRecord<>(
              REPLY, request.key(), json.writeValueAsBytes(entitlement(question.customerId())));
      reply.headers().add(KafkaHeaders.CORRELATION_ID, correlation.value());
      ProviderMessages.send(kafka, reply);
    } catch (DataAccessException | TimeoutException unavailable) {
      LOG.warn("A Premium question got no answer: {}.", unavailable.getClass().getSimpleName());
    }
  }

  private LinkedHashMap<String, Object> entitlement(UUID customer) {
    var membership = memberships.read(customer);
    var reply = new LinkedHashMap<String, Object>();
    reply.put("version", 1);
    reply.put("customerId", customer);
    if (membership.startedAt() != null) {
      reply.put("startsAt", membership.startedAt().toString());
      reply.put("validUntil", membership.validUntil().toString());
    }
    return reply;
  }

  private Question read(byte[] message) {
    try {
      return message == null ? null : json.readValue(message, Question.class);
    } catch (JacksonException malformed) {
      return null;
    }
  }
}
