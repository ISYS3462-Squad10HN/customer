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
import java.util.function.LongSupplier;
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

  // Includes the two-second listing lookup, all producer waits, reply waits and retry pauses.
  // Leave time for Commerce and the gateway to answer the browser's ten-second request.
  private static final Duration TOTAL_BUDGET = Duration.ofMillis(8500);
  private static final long PRODUCER_MAX_BLOCK_NANOS = Duration.ofMillis(500).toNanos();
  private static final int MAX_WAITING = 64;
  private static final long MAX_AMOUNT = 9007199254740991L;
  private final ProviderMessages messages;
  private final RoomListing listing;
  private final Duration attemptBudget;
  private final LongSupplier clock;
  private final ProviderQuoteAssignment assignment;
  private final JsonMapper json = new JsonMapper();

  private record Pending(
      String orderId, Object assignment, long stop, CompletableFuture<byte[]> reply) {}

  private final ConcurrentMap<UUID, Pending> pending = new ConcurrentHashMap<>();
  private final Semaphore capacity = new Semaphore(MAX_WAITING);

  ProviderQuoteExchange(
      ProviderMessages messages,
      RoomListing listing,
      ProviderQuoteAssignment assignment,
      Duration attemptBudget) {
    this(messages, listing, assignment, attemptBudget, System::nanoTime);
  }

  ProviderQuoteExchange(
      ProviderMessages messages,
      RoomListing listing,
      ProviderQuoteAssignment assignment,
      Duration attemptBudget,
      LongSupplier clock) {
    this.messages = messages;
    this.listing = listing;
    this.assignment = assignment;
    this.attemptBudget = attemptBudget;
    this.clock = clock;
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
    long stop = clock.getAsLong() + TOTAL_BUDGET.toNanos();
    Object token = assignment.token();
    if (token == null) throw unavailable();
    try {
      // Names come first: without them a price could not be shown, so none is requested.
      var room = ask.accepted() == null ? listing.find(ask.stay()) : null;
      requireReady(token);
      var body = json.readTree(exchange(ask, stop, token));
      // QUOTED requires an explicit nullable discount ID. Missing is not the same as null,
      // and a number must never be coerced to an opaque Provider reference.
      if (body != null
          && body.path("status").isString()
          && "QUOTED".equals(body.path("status").asString())) {
        var discount = body.path("appliedDiscountId");
        if (!discount.isNull() && !discount.isString())
          throw new IllegalArgumentException("Invalid discount ID");
      }
      var reply = json.treeToValue(body, Reply.class);
      remaining(stop);
      requireReady(token);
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

  private long remaining(long deadline) throws TimeoutException {
    long left = deadline - clock.getAsLong();
    if (left <= 0) throw new TimeoutException("Quote deadline elapsed");
    return left;
  }

  private void requireReady(Object token) throws TimeoutException {
    if (token != assignment.token()) throw new TimeoutException("Quote reply consumer not ready");
  }

  private byte[] exchange(Ask ask, long stop, Object token) throws TimeoutException {
    var correlationId = UUID.randomUUID();
    var sentAt = Instant.now();
    var body = json.writeValueAsBytes(request(ask));
    var reply = new CompletableFuture<byte[]>();
    if (!capacity.tryAcquire()) throw new TimeoutException("Too many quotes are waiting");
    pending.put(correlationId, new Pending(ask.orderId().toString(), token, stop, reply));
    try {
      for (int attempt = 0; attempt < ATTEMPTS; attempt++) {
        if (attempt > 0) pause(attempt, stop);
        requireReady(token);
        remaining(stop);
        // A reply received between attempts may still be valid within the total quote deadline.
        if (reply.isDone()) return completed(reply, stop, token);
        // send() may spend up to 500 ms fetching producer metadata. Do not start it too late.
        if (remaining(stop) <= PRODUCER_MAX_BLOCK_NANOS) throw new TimeoutException();
        long now = clock.getAsLong();
        long deadline = now + Math.min(stop - now, attemptBudget.toNanos());
        try {
          messages.quoteRequest(
              ask.orderId().toString(), correlationId, sentAt, body, deadline, clock);
          requireReady(token);
          var value = reply.get(remaining(deadline), TimeUnit.NANOSECONDS);
          remaining(stop);
          remaining(deadline);
          requireReady(token);
          return value;
        } catch (TimeoutException silent) {
          LOG.debug("Quote attempt {} for order {} had no answer", attempt + 1, ask.orderId());
          requireReady(token);
          remaining(stop);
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

  private byte[] completed(CompletableFuture<byte[]> reply, long stop, Object token)
      throws ExecutionException, InterruptedException, TimeoutException {
    var value = reply.get(remaining(stop), TimeUnit.NANOSECONDS);
    remaining(stop);
    requireReady(token);
    return value;
  }

  private void pause(int attempt, long stop) throws InterruptedException, TimeoutException {
    int delay = 50 << (attempt - 1);
    long pause = TimeUnit.MILLISECONDS.toNanos(delay + ThreadLocalRandom.current().nextInt(delay));
    if (pause >= remaining(stop)) throw new TimeoutException();
    TimeUnit.NANOSECONDS.sleep(pause);
    remaining(stop);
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
      id = ProviderQuoteAssignment.LISTENER_ID,
      topics = ProviderMessages.QUOTE_REPLY,
      concurrency = "1",
      groupId = "${commerce.provider.kafka.quote-reply-group}",
      containerFactory = "providerQuoteReplies")
  void receive(ConsumerRecord<String, byte[]> message) {
    var correlationId = ProviderMessages.correlationId(message);
    var waiting = correlationId == null ? null : pending.get(correlationId);
    if (waiting != null
        && ProviderMessages.QUOTE_REPLY.equals(message.topic())
        && waiting.orderId().equals(message.key())
        && waiting.assignment() == assignment.token()
        && waiting.stop() - clock.getAsLong() > 0
        && message.value() != null
        && message.value().length <= 262144) waiting.reply().complete(message.value());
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
