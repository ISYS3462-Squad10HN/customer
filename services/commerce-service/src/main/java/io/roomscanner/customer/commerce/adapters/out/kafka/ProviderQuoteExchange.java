package io.roomscanner.customer.commerce.adapters.out.kafka;

import io.roomscanner.customer.commerce.CommerceError;
import io.roomscanner.customer.commerce.adapters.out.RoomListing;
import io.roomscanner.customer.commerce.application.OwnerQuotes;
import io.roomscanner.customer.commerce.domain.booking.BookingQuotePolicy.OwnerPrice;
import io.roomscanner.customer.commerce.domain.booking.BookingQuotePolicy.OwnerTerms;
import java.time.Duration;
import java.time.Instant;
import java.util.Currency;
import java.util.LinkedHashMap;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/** Asks the Provider Portal for a price over Kafka while the customer waits. */
class ProviderQuoteExchange implements OwnerQuotes {
  private static final Logger LOG = LoggerFactory.getLogger(ProviderQuoteExchange.class);

  /** One fewer than the contract allows: the browser stops waiting for a price after 10 seconds. */
  private static final int ATTEMPTS = 3;

  /** What the payment table can hold. */
  private static final Set<String> CHARGEABLE = Set.of("USD", "KRW");

  private static final int MAX_WAITING = 64;
  private static final long MAX_AMOUNT = 9007199254740991L;
  private final ProviderMessages messages;
  private final RoomListing listing;
  private final Duration deadline;
  private final JsonMapper json = new JsonMapper();
  private final ConcurrentMap<UUID, CompletableFuture<byte[]>> pending = new ConcurrentHashMap<>();
  private final Semaphore capacity = new Semaphore(MAX_WAITING);

  ProviderQuoteExchange(ProviderMessages messages, RoomListing listing, Duration deadline) {
    this.messages = messages;
    this.listing = listing;
    this.deadline = deadline;
  }

  private record Failure(String errorCode) {}

  private record Reply(
      String orderId,
      String status,
      String quoteId,
      Long amountMinor,
      String currency,
      String appliedDiscountId,
      Long discountAmountMinor,
      Instant expiresAt,
      Failure error) {}

  @Override
  public Offer quote(Ask ask) {
    // Names come first: without them a price could not be shown, so none is requested.
    var room = ask.accepted() == null ? listing.find(ask.stay()) : null;
    try {
      var reply = json.readValue(exchange(ask), Reply.class);
      if (reply == null || !ask.orderId().toString().equals(reply.orderId())) throw unavailable();
      if ("REJECTED".equals(reply.status())) throw rejected(reply.error());
      return new Offer(
          room == null ? null : room.providerName(),
          room == null ? null : room.roomName(),
          terms(reply),
          reply.appliedDiscountId());
    } catch (TimeoutException | JacksonException | IllegalArgumentException unusable) {
      LOG.warn("No usable Provider quote for order {}", ask.orderId());
      throw unavailable();
    }
  }

  private static OwnerTerms terms(Reply reply) {
    if (!"QUOTED".equals(reply.status())
        || reply.quoteId() == null
        || reply.quoteId().isBlank()
        || reply.quoteId().length() > 64
        || reply.amountMinor() == null
        || reply.amountMinor() < 1
        || reply.amountMinor() > MAX_AMOUNT
        || reply.currency() == null
        || !CHARGEABLE.contains(reply.currency())
        || reply.discountAmountMinor() == null
        || reply.discountAmountMinor() > MAX_AMOUNT
        || reply.expiresAt() == null) throw new IllegalArgumentException("Incomplete quote reply");
    var price =
        new OwnerPrice(
            Currency.getInstance(reply.currency()),
            reply.amountMinor(),
            reply.discountAmountMinor());
    return new OwnerTerms(reply.quoteId(), price, reply.expiresAt());
  }

  private byte[] exchange(Ask ask) throws TimeoutException {
    var correlationId = UUID.randomUUID();
    var sentAt = Instant.now();
    var body = json.writeValueAsBytes(request(ask));
    var reply = new CompletableFuture<byte[]>();
    if (!capacity.tryAcquire()) throw new TimeoutException("Too many quotes are waiting");
    pending.put(correlationId, reply);
    try {
      for (int attempt = 0; attempt < ATTEMPTS; attempt++) {
        if (attempt > 0) pause(attempt);
        long started = System.nanoTime();
        try {
          if (!reply.isDone())
            messages.request(
                ProviderMessages.QUOTE, ask.orderId().toString(), correlationId, sentAt, body);
          long left = deadline.toNanos() - (System.nanoTime() - started);
          return reply.get(left, TimeUnit.NANOSECONDS);
        } catch (TimeoutException silent) {
          LOG.debug("Quote attempt {} for order {} had no answer", attempt + 1, ask.orderId());
        }
      }
      throw new TimeoutException("The Provider Portal did not answer");
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      throw new TimeoutException("Interrupted");
    } catch (ExecutionException impossible) {
      throw new IllegalStateException(impossible);
    } finally {
      pending.remove(correlationId);
      capacity.release();
    }
  }

  private static void pause(int attempt) throws InterruptedException {
    int delay = 50 << (attempt - 1);
    Thread.sleep(delay + ThreadLocalRandom.current().nextInt(delay));
  }

  private static LinkedHashMap<String, Object> request(Ask ask) {
    var stay = ask.stay();
    var body = new LinkedHashMap<String, Object>();
    body.put("originSquadId", ProviderMessages.SQUAD);
    body.put("orderId", ask.orderId().toString());
    body.put("providerId", stay.providerId().toString());
    body.put("roomId", stay.roomId().toString());
    body.put("checkInDate", stay.checkInDate().toString());
    body.put("checkOutDate", stay.checkOutDate().toString());
    body.put("roomQuantity", stay.roomQuantity());
    body.put("adults", stay.adults());
    body.put("children", stay.children());
    body.put("membershipTier", ask.membershipValidUntil() == null ? "STANDARD" : "PREMIUM");
    if (ask.membershipValidUntil() != null)
      body.put("membershipValidUntil", ask.membershipValidUntil().toString());
    return body;
  }

  /** Every running instance needs its own group, or a reply could reach an instance not waiting. */
  @KafkaListener(
      topics = ProviderMessages.QUOTE_REPLY,
      groupId = "${commerce.provider.kafka.quote-reply-group}",
      containerFactory = "providerQuoteReplies")
  void receive(ConsumerRecord<String, byte[]> message) {
    var correlationId = ProviderMessages.correlationId(message);
    var waiting = correlationId == null ? null : pending.get(correlationId);
    if (waiting != null) waiting.complete(message.value());
  }

  private static CommerceError rejected(Failure error) {
    LOG.info("Provider rejected a quote: {}", error == null ? null : error.errorCode());
    return new CommerceError(422, "ROOM_UNAVAILABLE", "The hotel cannot offer this stay.");
  }

  private static CommerceError unavailable() {
    return new CommerceError(
        503, "SERVICE_UNAVAILABLE", "The hotel could not confirm this price. Try again.");
  }
}
