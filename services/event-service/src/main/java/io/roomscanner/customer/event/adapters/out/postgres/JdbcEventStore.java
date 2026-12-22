package io.roomscanner.customer.event.adapters.out.postgres;

import io.roomscanner.customer.event.application.EventAdministration.ScheduleChange;
import io.roomscanner.customer.event.application.EventCatalogue;
import io.roomscanner.customer.event.domain.RegionalEvent;
import io.roomscanner.customer.event.domain.RegionalEvent.Details;
import io.roomscanner.customer.event.domain.RegionalEvent.Market;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionOperations;

public final class JdbcEventStore implements EventCatalogue.Store {
  private static final String INSERT =
      """
      INSERT INTO regional_event (event_id, name, description, city, country, city_code, time_zone,
              start_date, end_date, revision, schedule_version, deleted_at)
      VALUES (:id, :name, :description, :city, :country, :cityCode, :timeZone,
              :startDate, :endDate, :revision, :scheduleVersion, :deletedAt)
      """;
  private static final String REPLACE =
      """
      UPDATE regional_event SET name = :name, description = :description, city = :city, country = :country,
              city_code = :cityCode, time_zone = :timeZone, start_date = :startDate, end_date = :endDate,
              revision = :revision, schedule_version = :scheduleVersion, deleted_at = :deletedAt
      WHERE event_id = :id AND revision = :expected AND deleted_at IS NULL
      """;
  private final JdbcClient sql;
  private final TransactionOperations transactions;

  public JdbcEventStore(JdbcClient sql, TransactionOperations transactions) {
    this.sql = sql;
    this.transactions = transactions;
  }

  @Override
  public Optional<RegionalEvent> find(UUID id) {
    return sql.sql(
            """
            SELECT event_id, name, description, city, country, city_code, time_zone,
                   start_date, end_date, revision, schedule_version, deleted_at
            FROM regional_event WHERE event_id = :id
            """)
        .param("id", id)
        .query((row, number) -> readEvent(row))
        .optional();
  }

  @Override
  public List<EventCatalogue.Entry> page(
      UUID customer, String country, String code, UUID after, int limit) {
    String query =
        """
        SELECT e.*, EXISTS (SELECT 1 FROM regional_event_favourite f
          WHERE f.event_id = e.event_id AND f.customer_id = :customer AND f.active) AS saved
        FROM regional_event e WHERE e.deleted_at IS NULL
        """;
    if (country != null) query += " AND e.country = :country";
    if (code != null) query += " AND e.city_code = :code";
    if (after != null) query += " AND e.event_id > :after";
    var statement =
        sql.sql(query + " ORDER BY e.event_id LIMIT :limit")
            .param("customer", customer)
            .param("limit", limit);
    if (country != null) statement.param("country", country);
    if (code != null) statement.param("code", code);
    if (after != null) statement.param("after", after);
    return statement
        .query((row, n) -> new EventCatalogue.Entry(readEvent(row), row.getBoolean("saved")))
        .list();
  }

  static RegionalEvent readEvent(ResultSet row) throws SQLException {
    var market =
        new Market(
            row.getString("city"),
            row.getString("country"),
            row.getString("city_code"),
            ZoneId.of(row.getString("time_zone")));
    var details =
        new Details(
            row.getString("name"),
            row.getString("description"),
            market,
            row.getObject("start_date", LocalDate.class),
            row.getObject("end_date", LocalDate.class));
    var deletedAt = row.getObject("deleted_at", OffsetDateTime.class);
    return new RegionalEvent(
        row.getObject("event_id", UUID.class),
        details,
        row.getInt("revision"),
        row.getInt("schedule_version"),
        deletedAt == null ? null : deletedAt.toInstant());
  }

  @Override
  public void insert(RegionalEvent event) {
    fields(sql.sql(INSERT), event).update();
  }

  @Override
  public boolean replace(RegionalEvent event, int expectedRevision, ScheduleChange change) {
    return Boolean.TRUE.equals(
        transactions.execute(
            status -> {
              if (fields(sql.sql(REPLACE), event).param("expected", expectedRevision).update()
                  == 0) {
                return false;
              }
              if (change != ScheduleChange.KEEP) {
                sql.sql(
                        """
                        INSERT INTO regional_event_schedule_change (event_id, schedule_version, change_type)
                        VALUES (:id, :scheduleVersion, :change)
                        """)
                    .param("id", event.id())
                    .param("scheduleVersion", event.scheduleVersion())
                    .param("change", change.name())
                    .update();
              }
              return true;
            }));
  }

  private static JdbcClient.StatementSpec fields(
      JdbcClient.StatementSpec sql, RegionalEvent event) {
    var details = event.details();
    var market = details.market();
    var deletedAt = event.deletedAt();
    return sql.param("id", event.id())
        .param("name", details.name())
        .param("description", details.description())
        .param("city", market.city())
        .param("country", market.country())
        .param("cityCode", market.cityCode())
        .param("timeZone", market.timeZone().getId())
        .param("startDate", details.startDate())
        .param("endDate", details.endDate())
        .param("revision", event.revision())
        .param("scheduleVersion", event.scheduleVersion())
        .param(
            "deletedAt",
            deletedAt == null ? null : deletedAt.atOffset(ZoneOffset.UTC),
            Types.TIMESTAMP_WITH_TIMEZONE);
  }
}
