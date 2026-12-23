package io.roomscanner.customer.commerce.application;

import io.roomscanner.customer.commerce.CommerceError;
import io.roomscanner.customer.commerce.Ids;
import io.roomscanner.customer.commerce.application.PartnerCheckout.*;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/** Local PMS simulator. Kafka carries durable outbox pointers, never guest data or credentials. */
@Service
@Profile("commerce-demo")
public class PartnerFixtureRelay {
  private final PartnerCheckout owner;
  private final CommerceStore requests;
  private final CommerceOutbox outbox;
  private final ReplyCache cache;
  private final TransactionTemplate tx;
  private final JdbcTemplate db;
  private final Clock clock;
  private final JsonMapper json = new JsonMapper();

  public PartnerFixtureRelay(
      PartnerCheckout owner,
      CommerceStore requests,
      CommerceOutbox outbox,
      TransactionTemplate tx,
      JdbcTemplate db,
      Clock clock,
      ReplyCache cache) {
    this.cache = cache;
    this.owner = owner;
    this.requests = requests;
    this.outbox = outbox;
    this.tx = tx;
    this.db = db;
    this.clock = clock;
  }

  private record Command(
      UUID customer,
      String key,
      UUID orderId,
      QuoteRequest quote,
      Event event,
      Instant receivedAt) {}

  private record Reply(UUID orderId, int status, String code, String message) {}

  public Order exchange(UUID customer, String key, UUID id, QuoteRequest quote, Event event) {
    var received = clock.instant();
    if (id == null && (quote == null || quote.stay() == null)
        || id != null && (event == null || event.action() == null))
      throw new IllegalArgumentException();
    var kind =
        id == null
            ? "PMS_QUOTE"
            : switch (event.action()) {
              case "OWNER_PAID", "LOST_REPLY" -> "PMS_CREATE";
              case "CANCEL" -> "PMS_CANCEL";
              case "CREATE_RESOLVED", "BOOKING_CONFIRMED" -> "PMS_OUTCOME";
              case "REFUNDED", "REFUND_FAILED" -> "PMS_PAYMENT";
              default -> throw new IllegalArgumentException();
            };
    var operation = id == null ? "PMS_QUOTE" : "PMS_EVENT";
    var correlation =
        tx.execute(
            ignored -> {
              UUID previous =
                  requests.reserveKey(customer, operation, key, id + ":" + quote + ":" + event);
              if (previous != null) return previous;
              var request = Ids.next();
              var command = new Command(customer, key, id, quote, event, received);
              outbox.enqueue(
                  kind,
                  id == null ? quote.stay().roomId() : id,
                  request.toString(),
                  json.writeValueAsString(command));
              requests.bindKey(customer, operation, key, request);
              return request;
            });
    return awaitReply(customer, correlation);
  }

  // Only a consumed Kafka reply can release a waiter, not a reply waiting in the outbox.
  public void receiveReply(String eventId, String correlation, String payload) {
    if (claim(eventId)) cache.put(correlation, payload);
  }

  // No open transaction while the broker is offline. A retry can find the reply after a restart.
  private Order awaitReply(UUID customer, UUID correlation) {
    long start = System.nanoTime();
    // Probe once per HTTP attempt, not every 100 ms during a Redis outage. Always load the
    // current customer-scoped order; errors and malformed cache entries require durable evidence.
    var cached = cache.find(correlation.toString());
    if (cached.isPresent()) {
      try {
        var reply = json.readValue(cached.get(), Reply.class);
        if (reply != null && reply.status() == 200 && reply.orderId() != null)
          return owner.get(customer, reply.orderId());
      } catch (JacksonException malformed) {
        // A stale cache format is a miss.
      } catch (CommerceError missing) {
        if (missing.status() != 404) throw missing;
      }
    }
    do {
      var replies =
          db.queryForList(
              """
          select o.payload::text from commerce_outbox o join commerce_inbox i
            on i.source='local' and i.event_id=o.id::text
          where o.kind='PMS_REPLY' and o.dedup_key=?""",
              String.class,
              correlation.toString());
      if (!replies.isEmpty()) {
        var reply = json.readValue(replies.getFirst(), Reply.class);
        if (reply.status() != 200)
          throw new CommerceError(reply.status(), reply.code(), reply.message());
        return owner.get(customer, reply.orderId());
      }
      try {
        Thread.sleep(100);
      } catch (InterruptedException interrupted) {
        Thread.currentThread().interrupt();
        break;
      }
    } while (System.nanoTime() - start < TimeUnit.SECONDS.toNanos(10));
    throw new CommerceError(
        503,
        "PARTNER_PENDING",
        "The owner has not replied yet. Check Partner stays in Trips before trying again.");
  }

  public void receive(String eventId, UUID partitionKey, String correlation, String payload) {
    final Command command;
    try {
      command = json.readValue(payload, Command.class);
    } catch (JacksonException unreadable) {
      // It can never succeed. Without a receipt the outbox would resend it every 30 seconds.
      System.getLogger(PartnerFixtureRelay.class.getName())
          .log(System.Logger.Level.ERROR, "Rejected unreadable partner command {0}", eventId);
      reject(
          eventId,
          partitionKey,
          correlation,
          new CommerceError(
              500,
              "COMMAND_UNREADABLE",
              "This request could not be processed. Check Partner stays in Trips before trying again."));
      return;
    }
    try {
      // Commit the fixture mutation, response and receipt together before Kafka advances.
      tx.executeWithoutResult(
          ignored -> {
            if (!claim(eventId)) return;
            var result =
                command.orderId() == null
                    ? owner.quote(command.customer(), command.key(), command.quote())
                    : owner.apply(
                        command.customer(),
                        command.orderId(),
                        command.key(),
                        command.event(),
                        command.receivedAt());
            reply(partitionKey, correlation, new Reply(result.orderId(), 200, null, null));
          });
    } catch (CommerceError error) {
      if (error.status() >= 500) throw error;
      // The owner's transaction rolled back. Only a definitive rejection is acknowledged.
      reject(eventId, partitionKey, correlation, error);
    }
  }

  private void reject(String eventId, UUID partitionKey, String correlation, CommerceError error) {
    tx.executeWithoutResult(
        ignored -> {
          if (claim(eventId))
            reply(
                partitionKey,
                correlation,
                new Reply(null, error.status(), error.code(), error.getMessage()));
        });
  }

  private boolean claim(String eventId) {
    return db.update(
            "insert into commerce_inbox(source,event_id) values ('local',?) on conflict do nothing",
            eventId)
        == 1;
  }

  private void reply(UUID partitionKey, String correlation, Reply reply) {
    outbox.enqueue("PMS_REPLY", partitionKey, correlation, json.writeValueAsString(reply));
  }
}
