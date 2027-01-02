package io.roomscanner.customer.event.adapters.out.postgres;

import io.roomscanner.customer.event.application.EventFavouriteService;
import io.roomscanner.customer.event.application.EventFavouriteService.Favourite;
import io.roomscanner.customer.event.application.EventFavouriteService.Page;
import io.roomscanner.customer.event.application.EventFavouriteService.Store;
import io.roomscanner.customer.event.application.EventFavouriteService.SuggestionRecipient;
import io.roomscanner.customer.event.domain.RegionalEvent;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionOperations;

public final class JdbcEventFavouriteStore implements Store {
  private final JdbcClient sql;
  private final TransactionOperations transactions;

  public JdbcEventFavouriteStore(JdbcClient sql, TransactionOperations transactions) {
    this.sql = sql;
    this.transactions = transactions;
  }

  @Override
  public Optional<Favourite> save(UUID customerId, UUID eventId, UUID newFavouriteId, Instant now) {
    return transactions.execute(
        status ->
            lockLiveEvent(eventId)
                .map(
                    event -> {
                      // Under the event lock: do not promise work the dispatcher cannot claim.
                      EventFavouriteService.requireSuggestionMarket(event);
                      return activate(customerId, newFavouriteId, now, event);
                    }));
  }

  private Favourite activate(
      UUID customerId, UUID newFavouriteId, Instant now, RegionalEvent event) {
    var existing =
        sql.sql(
                """
                SELECT f.favourite_id, f.favourited_at, f.active, j.published_at
                FROM regional_event_favourite f
                LEFT JOIN regional_event_suggestion_job j ON j.favourite_id = f.favourite_id
                  AND NOT f.planning_pending AND j.status = 'SENT' AND j.schedule_version = :version
                WHERE f.customer_id = :customerId AND f.event_id = :eventId
                """)
            .param("version", event.scheduleVersion())
            .param("customerId", customerId)
            .param("eventId", event.id())
            .query(
                (row, number) ->
                    new SavedFavourite(
                        row.getObject("favourite_id", UUID.class),
                        row.getObject("favourited_at", OffsetDateTime.class).toInstant(),
                        row.getBoolean("active"),
                        row.getObject("published_at", OffsetDateTime.class)))
            .optional();
    if (existing.isPresent() && existing.get().active()) {
      var favourite = existing.get();
      return new Favourite(
          favourite.id(),
          event,
          favourite.favouritedAt(),
          favourite.publishedAt() == null ? null : favourite.publishedAt().toInstant());
    }

    Instant activation = now.truncatedTo(ChronoUnit.MICROS);
    OffsetDateTime activationTime = activation.atOffset(ZoneOffset.UTC);
    if (existing.isPresent()) {
      UUID id = existing.get().id();
      sql.sql(
              """
              UPDATE regional_event_favourite
              SET favourited_at = :now, active = TRUE, planning_pending = TRUE
              WHERE favourite_id = :id
              """)
          .param("now", activationTime)
          .param("id", id)
          .update();
      return new Favourite(id, event, activation);
    }

    sql.sql(
            """
            INSERT INTO regional_event_favourite
                (favourite_id, customer_id, event_id, favourited_at, active, planning_pending)
            VALUES (:id, :customerId, :eventId, :now, TRUE, TRUE)
            """)
        .param("id", newFavouriteId)
        .param("customerId", customerId)
        .param("eventId", event.id())
        .param("now", activationTime)
        .update();
    return new Favourite(newFavouriteId, event, activation);
  }

  @Override
  public boolean remove(UUID customerId, UUID eventId) {
    return Boolean.TRUE.equals(
        transactions.execute(
            status -> {
              if (lockLiveEvent(eventId).isEmpty()) {
                return false;
              }
              sql.sql(
                      """
                      UPDATE regional_event_favourite
                      SET active = FALSE, planning_pending = FALSE
                      WHERE customer_id = :customerId AND event_id = :eventId AND active = TRUE
                      """)
                  .param("customerId", customerId)
                  .param("eventId", eventId)
                  .update();
              sql.sql(
                      """
                      UPDATE regional_event_suggestion_job SET status = 'CANCELLED'
                      WHERE favourite_id IN (
                          SELECT favourite_id FROM regional_event_favourite
                          WHERE customer_id = :customerId AND event_id = :eventId
                      ) AND status <> 'CANCELLED'
                      """)
                  .param("customerId", customerId)
                  .param("eventId", eventId)
                  .update();
              return true;
            }));
  }

  @Override
  public Page list(UUID customerId, String cursor, int limit) {
    String query =
        """
        SELECT e.*, f.favourite_id, f.favourited_at
        FROM regional_event_favourite f JOIN regional_event e ON e.event_id = f.event_id
        WHERE f.customer_id = :customerId AND f.active = TRUE AND e.deleted_at IS NULL
        """;
    Cursor position = cursor == null ? null : Cursor.decode(customerId, cursor);
    if (position != null) {
      query +=
          """
          AND (f.favourited_at < :time OR (f.favourited_at = :time AND f.favourite_id < :id))
          """;
    }
    var statement =
        sql.sql(query + "ORDER BY f.favourited_at DESC, f.favourite_id DESC LIMIT :limit")
            .param("customerId", customerId)
            .param("limit", limit + 1);
    if (position != null) {
      statement
          .param("time", position.favouritedAt().atOffset(ZoneOffset.UTC))
          .param("id", position.id());
    }
    var rows =
        statement
            .query(
                (row, number) ->
                    new Favourite(
                        row.getObject("favourite_id", UUID.class),
                        JdbcEventStore.readEvent(row),
                        row.getObject("favourited_at", OffsetDateTime.class).toInstant()))
            .list();
    if (rows.size() <= limit) {
      return new Page(rows, null);
    }
    var last = rows.get(limit - 1);
    return new Page(
        rows.subList(0, limit), new Cursor(last.favouritedAt(), last.id()).encode(customerId));
  }

  /** Called only after the publisher acknowledges the correlation reserved for this job. */
  public boolean confirmPublication(UUID correlationId, Instant publishedAt) {
    return sql.sql(
                """
                UPDATE regional_event_suggestion_job j SET status = 'SENT', published_at = :sent
                WHERE j.correlation_id = :correlation AND j.status = 'SCHEDULED' AND j.due_at <= :sent
                  AND EXISTS (SELECT 1 FROM regional_event_favourite f
                    JOIN regional_event e ON e.event_id = f.event_id
                    WHERE f.favourite_id = j.favourite_id AND f.active AND NOT f.planning_pending
                      AND e.deleted_at IS NULL AND e.schedule_version = j.schedule_version)
                """)
            .param("correlation", correlationId)
            .param("sent", publishedAt.atOffset(ZoneOffset.UTC))
            .update()
        == 1;
  }

  @Override
  public Optional<SuggestionRecipient> findCurrentSuggestion(UUID correlationId) {
    return sql.sql(
            """
            SELECT e.*, f.customer_id, j.schedule_version AS requested_version
            FROM regional_event_suggestion_job j
            JOIN regional_event_favourite f ON f.favourite_id = j.favourite_id
            JOIN regional_event e ON e.event_id = f.event_id
            WHERE j.correlation_id = :id AND j.status = 'SENT'
                AND f.active = TRUE AND f.planning_pending = FALSE AND e.deleted_at IS NULL
                AND e.schedule_version = j.schedule_version
            """)
        .param("id", correlationId)
        .query(
            (row, number) ->
                new SuggestionRecipient(
                    row.getObject("customer_id", UUID.class),
                    JdbcEventStore.readEvent(row),
                    row.getInt("requested_version")))
        .optional();
  }

  private Optional<RegionalEvent> lockLiveEvent(UUID eventId) {
    // Serialize favourite changes with the event's soft delete and schedule revision updates.
    return sql.sql(
            "SELECT * FROM regional_event WHERE event_id = :id AND deleted_at IS NULL FOR UPDATE")
        .param("id", eventId)
        .query((row, number) -> JdbcEventStore.readEvent(row))
        .optional();
  }

  private record SavedFavourite(
      UUID id, Instant favouritedAt, boolean active, OffsetDateTime publishedAt) {}

  private record Cursor(Instant favouritedAt, UUID id) {
    private String encode(UUID customerId) {
      String value = customerId + "/" + favouritedAt + "/" + id;
      return Base64.getUrlEncoder()
          .withoutPadding()
          .encodeToString(value.getBytes(StandardCharsets.UTF_8));
    }

    private static Cursor decode(UUID customerId, String token) {
      try {
        if (token.length() > 160) {
          throw new IllegalArgumentException();
        }
        var value = new String(Base64.getUrlDecoder().decode(token), StandardCharsets.UTF_8);
        String[] parts = value.split("/", -1);
        if (parts.length == 3 && customerId.toString().equals(parts[0])) {
          return new Cursor(Instant.parse(parts[1]), UUID.fromString(parts[2]));
        }
      } catch (IllegalArgumentException | DateTimeParseException ignored) {
        // Reject malformed cursors with the same error as a cursor issued to a different owner.
      }
      throw new IllegalArgumentException("Invalid favourite cursor");
    }
  }
}
