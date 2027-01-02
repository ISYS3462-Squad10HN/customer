package io.roomscanner.customer.event.adapters.out.postgres;

import io.roomscanner.customer.event.domain.FavouriteSuggestionSchedule;
import io.roomscanner.customer.event.domain.RegionalEvent;
import java.time.Instant;
import java.time.ZoneOffset;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionOperations;

/** Materializes one event's pending plans atomically. Dispatch and Premium checks are separate. */
public final class JdbcSuggestionPlanner {
  private final JdbcClient sql;
  private final TransactionOperations transactions;

  public JdbcSuggestionPlanner(JdbcClient sql, TransactionOperations transactions) {
    this.sql = sql;
    this.transactions = transactions;
  }

  public boolean planNext(Instant now) {
    return Boolean.TRUE.equals(
        transactions.execute(
            status ->
                sql.sql(
                        """
                        SELECT e.* FROM regional_event e
                        WHERE EXISTS (SELECT 1 FROM regional_event_favourite f
                                      WHERE f.event_id = e.event_id AND f.planning_pending)
                           OR EXISTS (SELECT 1 FROM regional_event_schedule_change c
                                      WHERE c.event_id = e.event_id)
                        ORDER BY e.event_id LIMIT 1 FOR UPDATE SKIP LOCKED
                        """)
                    .query((row, index) -> JdbcEventStore.readEvent(row))
                    .optional()
                    .map(event -> plan(event, now))
                    .orElse(false)));
  }

  private boolean plan(RegionalEvent event, Instant now) {
    // Favourite writes and event edits take this same event lock. Collapse queued edits to
    // the current revision, leaving other favourites' in-flight correlations intact.
    var schedule = FavouriteSuggestionSchedule.plan(event, now);
    if (!event.details().market().supportsLocalSuggestions() || schedule.isEmpty()) {
      sql.sql(
              """
              UPDATE regional_event_suggestion_job SET status = 'CANCELLED'
              WHERE favourite_id IN (SELECT favourite_id FROM regional_event_favourite WHERE event_id = :event)
              """)
          .param("event", event.id())
          .update();
    } else {
      var due = schedule.get().dueAt().atOffset(ZoneOffset.UTC);
      sql.sql(
              """
              UPDATE regional_event_suggestion_job SET status = 'SCHEDULED', correlation_id = NULL, published_at = NULL,
                  due_at = :due, schedule_version = :version
              WHERE favourite_id IN (SELECT favourite_id FROM regional_event_favourite
                  WHERE event_id = :event AND active AND (planning_pending OR
                      regional_event_suggestion_job.schedule_version < :version))
              """)
          .param("event", event.id())
          .param("due", due)
          .param("version", event.scheduleVersion())
          .update();
      sql.sql(
              """
              INSERT INTO regional_event_suggestion_job (favourite_id, schedule_version, due_at, status)
              SELECT f.favourite_id, :version, :due, 'SCHEDULED' FROM regional_event_favourite f
              WHERE f.event_id = :event AND f.active AND f.planning_pending
                AND NOT EXISTS (SELECT 1 FROM regional_event_suggestion_job j WHERE j.favourite_id = f.favourite_id)
              """)
          .param("event", event.id())
          .param("due", due)
          .param("version", event.scheduleVersion())
          .update();
    }
    // Another worker can clear the pending rows between candidate selection and lock acquisition.
    // Count only work consumed by this transaction, not the event row selected above.
    int favourites =
        sql.sql(
                "UPDATE regional_event_favourite SET planning_pending = FALSE WHERE event_id ="
                    + " :event AND planning_pending")
            .param("event", event.id())
            .update();
    int changes =
        sql.sql(
                "DELETE FROM regional_event_schedule_change WHERE event_id = :event AND"
                    + " schedule_version <= :version")
            .param("event", event.id())
            .param("version", event.scheduleVersion())
            .update();
    return favourites > 0 || changes > 0;
  }
}
