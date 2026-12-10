package io.roomscanner.customer.event.adapters.out.postgres;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.roomscanner.customer.event.application.EventAdministration.ScheduleChange;
import io.roomscanner.customer.event.domain.RegionalEvent;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabase;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseBuilder;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseType;
import org.springframework.transaction.support.TransactionTemplate;

class JdbcEventStoreTest {
  private EmbeddedDatabase database;
  private JdbcClient sql;
  private JdbcEventStore store;
  private RegionalEvent event;

  @BeforeEach
  void setup() {
    database =
        new EmbeddedDatabaseBuilder()
            .generateUniqueName(true)
            .setType(EmbeddedDatabaseType.H2)
            .addScript("db/event/V001__regional_event_administration.sql")
            .build();
    sql = JdbcClient.create(database);
    store =
        new JdbcEventStore(
            sql, new TransactionTemplate(new DataSourceTransactionManager(database)));
    var market = new RegionalEvent.Market("Seoul", "KR", "KR-SEL", ZoneId.of("Asia/Seoul"));
    event =
        RegionalEvent.create(
            UUID.randomUUID(),
            new RegionalEvent.Details(
                "Festival",
                "Parade",
                market,
                LocalDate.of(2027, 4, 12),
                LocalDate.of(2027, 4, 18)));
    store.insert(event);
  }

  @AfterEach
  void close() {
    if (database != null) {
      database.shutdown();
    }
  }

  @Test
  void checksRevisionAndPersistsOnlyMaterialScheduleChanges() {
    assertThat(store.find(event.id())).contains(event);
    assertThat(store.find(UUID.randomUUID())).isEmpty();

    var d = event.details();
    var edited =
        event.update(
            new RegionalEvent.Details(
                d.name(), "A new description", d.market(), d.startDate(), d.endDate()));
    assertThat(store.replace(edited, event.revision(), ScheduleChange.KEEP)).isTrue();
    assertThat(store.replace(event.remove(Instant.EPOCH), event.revision(), ScheduleChange.CANCEL))
        .isFalse();
    assertThat(changes()).isEmpty();

    var moved =
        edited.update(
            new RegionalEvent.Details(
                d.name(), d.description(), d.market(), d.startDate().plusDays(1), d.endDate()));
    assertThat(store.replace(moved, edited.revision(), ScheduleChange.SUPERSEDE)).isTrue();
    var deleted = moved.remove(Instant.EPOCH);
    assertThat(store.replace(deleted, moved.revision(), ScheduleChange.CANCEL)).isTrue();
    assertThat(store.find(event.id())).contains(deleted);
    assertThat(changes()).containsExactly("SUPERSEDE", "CANCEL");
  }

  @Test
  void rollsBackEventUpdateWhenScheduleWriteFails() {
    sql.sql(
            """
                INSERT INTO regional_event_schedule_change (event_id, schedule_version, change_type)
                VALUES (:id, 2, 'SUPERSEDE')
                """)
        .param("id", event.id())
        .update();
    assertThatThrownBy(
            () ->
                store.replace(event.remove(Instant.EPOCH), event.revision(), ScheduleChange.CANCEL))
        .isInstanceOf(DataIntegrityViolationException.class);
    assertThat(store.find(event.id())).contains(event);
    assertThat(changes()).containsExactly("SUPERSEDE");
  }

  private java.util.List<String> changes() {
    return sql.sql(
            "SELECT change_type FROM regional_event_schedule_change ORDER BY schedule_version")
        .query(String.class)
        .list();
  }
}
