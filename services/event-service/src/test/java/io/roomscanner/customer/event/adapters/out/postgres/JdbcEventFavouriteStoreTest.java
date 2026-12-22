package io.roomscanner.customer.event.adapters.out.postgres;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.roomscanner.customer.event.application.EventAdministration.ScheduleChange;
import io.roomscanner.customer.event.application.EventFavouriteService.Favourite;
import io.roomscanner.customer.event.application.EventFavouriteService.SuggestionRecipient;
import io.roomscanner.customer.event.domain.RegionalEvent;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Base64;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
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

class JdbcEventFavouriteStoreTest {
  private static final Instant NOW = Instant.parse("2027-03-01T00:00:00Z");
  private final UUID customer = UUID.randomUUID();
  private EmbeddedDatabase database;
  private JdbcClient sql;
  private JdbcEventStore events;
  private JdbcEventFavouriteStore store;
  private RegionalEvent event;

  @BeforeEach
  void setup() {
    database =
        new EmbeddedDatabaseBuilder()
            .generateUniqueName(true)
            .setType(EmbeddedDatabaseType.H2)
            .addScript("db/event/V001__regional_event_administration.sql")
            .addScript("db/event/V002__event_favourites.sql")
            .addScript("db/event/V003__suggestion_publication.sql")
            .build();
    sql = JdbcClient.create(database);
    var transactions = new TransactionTemplate(new DataSourceTransactionManager(database));
    events = new JdbcEventStore(sql, transactions);
    store = new JdbcEventFavouriteStore(sql, transactions);
    event = createEvent();
  }

  @AfterEach
  void close() {
    if (database != null) {
      database.shutdown();
    }
  }

  @Test
  void concurrentSavesUseOneFavouriteAndOnlyOnePlanningFlag() throws Exception {
    var start = new CountDownLatch(1);
    try (var pool = Executors.newFixedThreadPool(2)) {
      var first =
          pool.submit(
              () -> {
                start.await();
                return save(customer, event, NOW);
              });
      var second =
          pool.submit(
              () -> {
                start.await();
                return save(customer, event, NOW.plusSeconds(1));
              });
      start.countDown();
      var active = first.get(5, TimeUnit.SECONDS);
      assertThat(second.get(5, TimeUnit.SECONDS)).isEqualTo(active);
      assertThat(planningCount()).isEqualTo(1);

      dispatch(active.id(), UUID.randomUUID());
      assertThat(save(customer, event, NOW.plusSeconds(2))).isEqualTo(active);
      assertThat(planningCount()).isZero();
    }
  }

  @Test
  void onlyOwnerCanRemoveAndTheOldCorrelationStaysCancelledAfterReactivation() {
    var favourite = save(customer, event, NOW);
    UUID correlation = UUID.randomUUID();
    dispatch(favourite.id(), correlation);
    assertThat(store.findCurrentSuggestion(correlation))
        .contains(new SuggestionRecipient(customer, event, event.scheduleVersion()));

    assertThat(store.remove(UUID.randomUUID(), event.id())).isTrue();
    assertThat(store.findCurrentSuggestion(correlation)).isPresent();
    assertThat(store.remove(customer, event.id())).isTrue();
    assertThat(store.remove(customer, event.id())).isTrue();
    assertThat(jobStatus(favourite.id())).isEqualTo("CANCELLED");
    assertThat(store.findCurrentSuggestion(correlation)).isEmpty();
    assertThat(store.list(customer, null, 50).items()).isEmpty();

    var reactivated = save(customer, event, NOW.plusSeconds(4));
    assertThat(reactivated.id()).isEqualTo(favourite.id());
    assertThat(reactivated.favouritedAt()).isEqualTo(NOW.plusSeconds(4));
    assertThat(planningCount()).isEqualTo(1);
    assertThat(store.findCurrentSuggestion(correlation)).isEmpty();
  }

  @Test
  void rollsBackRemovalIfCancellingTheJobFails() {
    var favourite = save(customer, event, NOW);
    UUID correlation = UUID.randomUUID();
    dispatch(favourite.id(), correlation);
    sql.sql(
            """
            ALTER TABLE regional_event_suggestion_job
            ADD CONSTRAINT reject_cancellation CHECK (status <> 'CANCELLED')
            """)
        .update();
    assertThatThrownBy(() -> store.remove(customer, event.id()))
        .isInstanceOf(DataIntegrityViolationException.class);
    assertThat(store.findCurrentSuggestion(correlation)).isPresent();
    assertThat(store.list(customer, null, 50).items()).containsExactly(favourite);
  }

  @Test
  void listsOnlyOwnedLiveFavouritesAcrossPagesAndRejectsInvalidCursors() {
    UUID otherCustomer = UUID.randomUUID();
    var first = save(customer, event, NOW);
    var second = save(customer, createEvent(), NOW);
    var newest = save(customer, createEvent(), NOW.plusSeconds(1));
    save(otherCustomer, createEvent(), NOW.plusSeconds(2));
    var deleted = createEvent();
    save(customer, deleted, NOW.plusSeconds(3));
    assertThat(events.replace(deleted.remove(NOW), deleted.revision(), ScheduleChange.CANCEL))
        .isTrue();
    assertThat(store.save(customer, deleted.id(), UUID.randomUUID(), NOW)).isEmpty();
    assertThat(store.remove(customer, deleted.id())).isFalse();

    var start = store.list(customer, null, 2);
    assertThat(start.items()).hasSize(2).startsWith(newest);
    assertThat(start.nextCursor()).isNotBlank();
    var end = store.list(customer, start.nextCursor(), 2);
    assertThat(end.nextCursor()).isNull();
    assertThat(java.util.stream.Stream.concat(start.items().stream(), end.items().stream()))
        .containsExactlyInAnyOrder(first, second, newest);
    String typedInvalid =
        Base64.getUrlEncoder()
            .encodeToString(
                (customer + "/bad/" + first.id())
                    .getBytes(java.nio.charset.StandardCharsets.UTF_8));
    for (String invalid : new String[] {"!", "x".repeat(161), "YQ", typedInvalid}) {
      assertThatThrownBy(() -> store.list(customer, invalid, 2))
          .isInstanceOf(IllegalArgumentException.class);
    }
    assertThatThrownBy(() -> store.list(otherCustomer, start.nextCursor(), 2))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void acceptsRepliesOnlyForTheCurrentSentJobAndUnchangedSchedule() {
    var favourite = save(customer, event, NOW);
    UUID correlation = UUID.randomUUID();
    assertThat(store.findCurrentSuggestion(correlation)).isEmpty();
    dispatch(favourite.id(), correlation);
    var d = event.details();
    var edited =
        event.update(
            new RegionalEvent.Details(
                d.name(), "Updated description", d.market(), d.startDate(), d.endDate()));
    assertThat(events.replace(edited, event.revision(), ScheduleChange.KEEP)).isTrue();
    assertThat(store.findCurrentSuggestion(correlation))
        .contains(new SuggestionRecipient(customer, edited, event.scheduleVersion()));

    var moved =
        edited.update(
            new RegionalEvent.Details(
                d.name(), d.description(), d.market(), d.startDate().plusDays(1), d.endDate()));
    assertThat(events.replace(moved, edited.revision(), ScheduleChange.SUPERSEDE)).isTrue();
    assertThat(store.findCurrentSuggestion(correlation)).isEmpty();
  }

  private JdbcSuggestionPlanner planner() {
    return new JdbcSuggestionPlanner(
        sql, new TransactionTemplate(new DataSourceTransactionManager(database)));
  }

  private Instant due(UUID id) {
    return sql.sql("SELECT due_at FROM regional_event_suggestion_job WHERE favourite_id = :id")
        .param("id", id)
        .query(java.time.OffsetDateTime.class)
        .single()
        .toInstant();
  }

  @Test
  void persistsSeoulCutoffAcrossRestartAndPlansLaterFavouritesImmediately() {
    Instant early = Instant.parse("2026-12-12T00:00:00Z");
    var andy = save(customer, event, early);
    assertThat(planner().planNext(early)).isTrue();
    assertThat(due(andy.id())).isEqualTo(Instant.parse("2027-02-10T15:00:00Z"));
    assertThat(planner().planNext(NOW)).isFalse();
    var tim = save(UUID.randomUUID(), event, NOW);
    assertThat(planner().planNext(NOW)).isTrue();
    assertThat(due(tim.id())).isEqualTo(NOW);
    assertThat(due(andy.id())).isEqualTo(Instant.parse("2027-02-10T15:00:00Z"));
    assertThat(planningCount()).isZero();
  }

  @Test
  void preservesSentJobsUntilScheduleChangesAndCancelsOnDeletion() {
    var favourite = save(customer, event, NOW);
    var correlation = UUID.randomUUID();
    dispatch(favourite.id(), correlation);
    var d = event.details();
    var edited =
        event.update(
            new RegionalEvent.Details(d.name(), "Edited", d.market(), d.startDate(), d.endDate()));
    events.replace(edited, event.revision(), ScheduleChange.KEEP);
    save(UUID.randomUUID(), edited, NOW);
    planner().planNext(NOW);
    assertThat(store.findCurrentSuggestion(correlation)).isPresent();
    var moved =
        edited.update(
            new RegionalEvent.Details(
                d.name(),
                d.description(),
                d.market(),
                d.startDate().plusMonths(2),
                d.endDate().plusMonths(2)));
    events.replace(moved, edited.revision(), ScheduleChange.SUPERSEDE);
    assertThat(planner().planNext(NOW)).isTrue();
    assertThat(due(favourite.id())).isEqualTo(Instant.parse("2027-04-10T15:00:00Z"));
    assertThat(jobStatus(favourite.id())).isEqualTo("SCHEDULED");
    assertThat(store.findCurrentSuggestion(correlation)).isEmpty();
    events.replace(moved.remove(NOW), moved.revision(), ScheduleChange.CANCEL);
    assertThat(planner().planNext(NOW)).isTrue();
    assertThat(jobStatus(favourite.id())).isEqualTo("CANCELLED");
    assertThat(planner().planNext(NOW)).isFalse();
  }

  @Test
  void retryAfterFailedPlanningDoesNotLoseOrDuplicateWork() {
    var favourite = save(customer, event, NOW);
    sql.sql(
            "ALTER TABLE regional_event_suggestion_job ADD CONSTRAINT reject_plan CHECK (status <>"
                + " 'SCHEDULED')")
        .update();
    assertThatThrownBy(() -> planner().planNext(NOW))
        .isInstanceOf(DataIntegrityViolationException.class);
    assertThat(planningCount()).isOne();
    sql.sql("ALTER TABLE regional_event_suggestion_job DROP CONSTRAINT reject_plan").update();
    assertThat(planner().planNext(NOW)).isTrue();
    store.remove(customer, event.id());
    assertThat(planner().planNext(NOW)).isFalse();
    assertThat(jobStatus(favourite.id())).isEqualTo("CANCELLED");
    save(customer, event, NOW.plusSeconds(5));
    assertThat(planner().planNext(NOW.plusSeconds(5))).isTrue();
    assertThat(due(favourite.id())).isEqualTo(NOW.plusSeconds(5));
  }

  @Test
  void twoWorkersProduceOnePlan() throws Exception {
    var favourite = save(customer, event, NOW);
    var start = new CountDownLatch(1);
    try (var pool = Executors.newFixedThreadPool(2)) {
      var a =
          pool.submit(
              () -> {
                start.await();
                return planner().planNext(NOW);
              });
      var b =
          pool.submit(
              () -> {
                start.await();
                return planner().planNext(NOW);
              });
      start.countDown();
      assertThat(java.util.List.of(a.get(5, TimeUnit.SECONDS), b.get(5, TimeUnit.SECONDS)))
          .containsExactlyInAnyOrder(true, false);
    }
    assertThat(due(favourite.id())).isEqualTo(NOW);
    assertThat(planner().planNext(NOW)).isFalse();
  }

  private RegionalEvent createEvent() {
    var market = new RegionalEvent.Market("Seoul", "KR", "KR-SEL", ZoneId.of("Asia/Seoul"));
    var current =
        RegionalEvent.create(
            UUID.randomUUID(),
            new RegionalEvent.Details(
                "Festival",
                "Parade",
                market,
                LocalDate.of(2027, 4, 12),
                LocalDate.of(2027, 4, 18)));
    events.insert(current);
    return current;
  }

  private Favourite save(UUID owner, RegionalEvent toSave, Instant now) {
    return store.save(owner, toSave.id(), UUID.randomUUID(), now).orElseThrow();
  }

  private int planningCount() {
    return sql.sql("SELECT COUNT(*) FROM regional_event_favourite WHERE planning_pending = TRUE")
        .query(Integer.class)
        .single();
  }

  private void dispatch(UUID favourite, UUID correlation) {
    sql.sql(
            """
            INSERT INTO regional_event_suggestion_job
                (favourite_id, schedule_version, correlation_id, due_at, status)
            VALUES (:id, 1, :correlation, CURRENT_TIMESTAMP, 'SENT')
            """)
        .param("id", favourite)
        .param("correlation", correlation)
        .update();
    sql.sql("UPDATE regional_event_favourite SET planning_pending = FALSE WHERE favourite_id = :id")
        .param("id", favourite)
        .update();
  }

  private String jobStatus(UUID favourite) {
    return sql.sql("SELECT status FROM regional_event_suggestion_job WHERE favourite_id = :id")
        .param("id", favourite)
        .query(String.class)
        .single();
  }
}
