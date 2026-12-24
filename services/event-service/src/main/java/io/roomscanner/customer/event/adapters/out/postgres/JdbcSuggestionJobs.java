package io.roomscanner.customer.event.adapters.out.postgres;

import io.roomscanner.customer.event.application.EventFavouriteService;
import io.roomscanner.customer.event.application.ProviderSuggestionExchange;
import io.roomscanner.customer.event.application.ProviderSuggestionExchange.Jobs;
import io.roomscanner.customer.event.application.ProviderSuggestionExchange.ReplyPayload;
import io.roomscanner.customer.event.application.ProviderSuggestionExchange.Request;
import io.roomscanner.customer.event.application.ProviderSuggestionExchange.RequestPayload;
import io.roomscanner.customer.event.application.ProviderSuggestionExchange.Status;
import io.roomscanner.customer.event.application.SuggestionInbox;
import io.roomscanner.customer.event.domain.FavouriteSuggestionSchedule;
import io.roomscanner.customer.event.domain.RegionalEvent;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionOperations;
import tools.jackson.databind.json.JsonMapper;

/** One durable request per current favourite plan. No transaction spans a Kafka send. */
public final class JdbcSuggestionJobs implements Jobs {
  private static final String CURRENT =
      """
      FROM regional_event_suggestion_job j
      JOIN regional_event_favourite f ON f.favourite_id = j.favourite_id
      JOIN regional_event e ON e.event_id = f.event_id
      WHERE f.active AND NOT f.planning_pending AND e.deleted_at IS NULL
        AND j.schedule_version = e.schedule_version
        AND j.status IN ('SCHEDULED','SENT')
      """;
  private final JdbcClient sql;
  private final TransactionOperations tx;
  private final JdbcEventFavouriteStore store;
  private final EventFavouriteService favourites;
  private final Clock clock;
  private final JsonMapper json = JsonMapper.builder().build();

  public JdbcSuggestionJobs(
      JdbcClient sql, TransactionOperations tx, EventFavouriteService favourites, Clock clock) {
    this.sql = sql;
    this.tx = tx;
    this.favourites = favourites;
    this.clock = clock;
    store = new JdbcEventFavouriteStore(sql, tx);
  }

  private record Claim(Request request, UUID customer, boolean published) {}

  /**
   * The publisher must return only after acknowledgement. A timeout leaves the same request due for
   * retry.
   */
  public boolean dispatchNext(Consumer<Request> publish) {
    Claim claim = tx.execute(ignored -> claimNext(clock.instant()));
    if (claim == null) return false;
    var request = claim.request();
    if (!favourites.activePremium(claim.customer())) return true;
    // The favourite may have changed during the entitlement read.
    if (!current(request.correlationId(), claim.customer(), false)) return true;
    publish.accept(request);
    if (!claim.published()) store.confirmPublication(request.correlationId(), clock.instant());
    return true;
  }

  private Claim claimNext(Instant now) {
    var at = now.atOffset(ZoneOffset.UTC);
    var row =
        sql.sql(
                "SELECT e.*, f.favourite_id, f.customer_id, j.correlation_id, j.status "
                    + CURRENT
                    + """
                    AND j.due_at <= :now
                    AND ((j.status='SCHEDULED' AND j.correlation_id IS NULL) OR EXISTS (
                      SELECT 1 FROM regional_event_exchange x WHERE x.correlation_id=j.correlation_id
                      AND x.completed_at IS NULL AND x.retry_at <= :now))
                    ORDER BY j.due_at, j.favourite_id LIMIT 1 FOR UPDATE SKIP LOCKED
                    """)
            .param("now", at)
            .query(
                (r, i) -> {
                  var id = r.getObject("correlation_id", UUID.class);
                  var event = JdbcEventStore.readEvent(r);
                  var favourite = r.getObject("favourite_id", UUID.class);
                  var customer = r.getObject("customer_id", UUID.class);
                  return new Candidate(
                      id, event, favourite, customer, "SENT".equals(r.getString("status")));
                })
            .optional();
    if (row.isEmpty()) return null;
    var c = row.get();
    if (FavouriteSuggestionSchedule.plan(c.event(), now).isEmpty()) {
      sql.sql("UPDATE regional_event_suggestion_job SET status='CANCELLED' WHERE favourite_id=:id")
          .param("id", c.favourite())
          .update();
      return null;
    }
    var retry = at.plusSeconds(60);
    Request request;
    if (c.id() == null) {
      request =
          ProviderSuggestionExchange.request(UUID.randomUUID(), c.favourite(), c.event(), now);
      sql.sql("UPDATE regional_event_suggestion_job SET correlation_id=:id WHERE favourite_id=:f")
          .param("id", request.correlationId())
          .param("f", c.favourite())
          .update();
      sql.sql(
              "INSERT INTO regional_event_exchange(correlation_id,request_body,retry_at) VALUES"
                  + " (:id,:body,:retry)")
          .param("id", request.correlationId())
          .param("body", json.writeValueAsString(request))
          .param("retry", retry)
          .update();
    } else {
      if (sql.sql(
                  "UPDATE regional_event_exchange SET retry_at=:retry WHERE correlation_id=:id AND"
                      + " completed_at IS NULL AND retry_at<=:now")
              .param("retry", retry)
              .param("now", at)
              .param("id", c.id())
              .update()
          != 1) return null;
      request = read(c.id());
    }
    return new Claim(request, c.customer(), c.published());
  }

  private record Candidate(
      UUID id, RegionalEvent event, UUID favourite, UUID customer, boolean published) {}

  private Request read(UUID id) {
    return json.readValue(
        sql.sql("SELECT request_body FROM regional_event_exchange WHERE correlation_id=:id")
            .param("id", id)
            .query(String.class)
            .single(),
        Request.class);
  }

  private boolean current(UUID id, UUID customer, boolean lock) {
    return sql.sql(
            "SELECT e.* "
                + CURRENT
                + """
                AND j.correlation_id=:id AND f.customer_id=:customer
                AND EXISTS (SELECT 1 FROM regional_event_exchange x WHERE x.correlation_id=j.correlation_id AND x.completed_at IS NULL)
                """
                + (lock ? " FOR UPDATE" : ""))
        .param("id", id)
        .param("customer", customer)
        .query((r, i) -> JdbcEventStore.readEvent(r))
        .optional()
        .flatMap(e -> FavouriteSuggestionSchedule.plan(e, clock.instant()))
        .isPresent();
  }

  @Override
  public Optional<RequestPayload> awaitingReply(UUID id) {
    var status =
        sql.sql(
                "SELECT j.status "
                    + CURRENT
                    + """
                    AND j.correlation_id=:id AND EXISTS (SELECT 1 FROM regional_event_exchange x
                      WHERE x.correlation_id=j.correlation_id AND x.completed_at IS NULL)
                    """)
            .param("id", id)
            .query(String.class)
            .optional();
    if (status.isEmpty()) return Optional.empty();
    // A reply can race the producer acknowledgement. Do not commit the offset yet.
    if (status.get().equals("SCHEDULED"))
      throw new IllegalStateException("Suggestion publication still pending");
    return Optional.of(read(id).payload());
  }

  @Override
  public boolean completeIfCurrent(UUID id, UUID customer, ReplyPayload reply) {
    return Boolean.TRUE.equals(
        tx.execute(
            ignored -> {
              if (!current(id, customer, true)
                  || favourites.eligibleSuggestionRecipient(id).filter(customer::equals).isEmpty())
                return false;
              boolean notify = reply.status() != Status.INVALID_LOCATION;
              return sql.sql(
                          """
                          UPDATE regional_event_exchange SET completed_at=:now,recipient_id=:customer,delivery_body=:body, delivery_state=:state, retry_at=:now
                          WHERE correlation_id=:id AND completed_at IS NULL
                          """)
                      .param("id", id)
                      .param("now", clock.instant().atOffset(ZoneOffset.UTC))
                      .param("customer", notify ? customer : null)
                      .param("state", notify ? "PENDING" : null)
                      .param("body", notify ? json.writeValueAsString(reply) : null)
                      .update()
                  == 1;
            }));
  }

  private record Pending(UUID id, UUID recipient, String reply, int attempt) {}

  public boolean deliverNext(SuggestionInbox inbox) {
    var now = clock.instant().atOffset(ZoneOffset.UTC);
    var pending =
        tx.execute(
            status -> {
              var row =
                  sql.sql(
                          """
                          SELECT correlation_id,recipient_id,delivery_body,delivery_attempt
                          FROM regional_event_exchange WHERE delivery_state='PENDING' AND retry_at<=:now
                          ORDER BY retry_at,correlation_id LIMIT 1 FOR UPDATE SKIP LOCKED
                          """)
                      .param("now", now)
                      .query(
                          (r, i) ->
                              new Pending(
                                  r.getObject(1, UUID.class),
                                  r.getObject(2, UUID.class),
                                  r.getString(3),
                                  r.getInt(4) + 1))
                      .optional();
              if (row.isEmpty()) return null;
              var item = row.get();
              sql.sql(
                      "UPDATE regional_event_exchange SET delivery_attempt=:attempt,retry_at=:retry"
                          + " WHERE correlation_id=:id")
                  .param("attempt", item.attempt())
                  .param("retry", now.plusSeconds(60))
                  .param("id", item.id())
                  .update();
              return item;
            });
    if (pending == null) return false;
    String outcome;
    if (favourites
        .eligibleSuggestionRecipient(pending.id())
        .filter(pending.recipient()::equals)
        .isEmpty()) {
      outcome = "SUPPRESSED";
    } else {
      var request = read(pending.id());
      var reply = json.readValue(pending.reply(), ReplyPayload.class);
      SuggestionInbox.V1 intent;
      try {
        intent = SuggestionInbox.V1.project(request, pending.recipient(), reply);
      } catch (IllegalArgumentException incompatible) {
        finish(pending, "BLOCKED");
        return true;
      }
      outcome = inbox.accept(json.writeValueAsBytes(intent)) ? "ACCEPTED" : "SUPPRESSED";
    }
    finish(pending, outcome);
    return true;
  }

  private void finish(Pending item, String outcome) {
    sql.sql(
            """
            UPDATE regional_event_exchange SET delivery_state=:state
            WHERE correlation_id=:id AND delivery_state='PENDING' AND delivery_attempt=:attempt
            """)
        .param("state", outcome)
        .param("attempt", item.attempt())
        .param("id", item.id())
        .update();
  }
}
