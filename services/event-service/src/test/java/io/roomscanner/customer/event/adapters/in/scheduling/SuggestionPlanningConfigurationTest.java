package io.roomscanner.customer.event.adapters.in.scheduling;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseBuilder;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseType;

class SuggestionPlanningConfigurationTest {
  @Test
  void disabledUnlessExplicitlyEnabled() {
    new ApplicationContextRunner()
        .withUserConfiguration(SuggestionPlanningConfiguration.class)
        .run(context -> assertThat(context).doesNotHaveBean(SuggestionPlanningConfiguration.class));
  }

  @Test
  void enabledWorkerDrainsPendingPlans() {
    var database =
        new EmbeddedDatabaseBuilder()
            .generateUniqueName(true)
            .setType(EmbeddedDatabaseType.H2)
            .addScript("db/event/V001__regional_event_administration.sql")
            .addScript("db/event/V002__event_favourites.sql")
            .addScript("db/event/V003__suggestion_publication.sql")
            .build();
    try {
      var sql = JdbcClient.create(database);
      var id = UUID.randomUUID();
      sql.sql(
              """
              INSERT INTO regional_event VALUES (:id, 'Festival', 'Parade', 'Seoul', 'KR', 'KR-SEL',
              'Asia/Seoul', DATE '2099-04-12', DATE '2099-04-18', 1, 1, NULL)
              """)
          .param("id", id)
          .update();
      sql.sql(
              """
              INSERT INTO regional_event_favourite VALUES (:fav, :owner, :id, CURRENT_TIMESTAMP, TRUE, TRUE)
              """)
          .param("fav", UUID.randomUUID())
          .param("owner", UUID.randomUUID())
          .param("id", id)
          .update();
      new ApplicationContextRunner()
          .withUserConfiguration(SuggestionPlanningConfiguration.class)
          .withBean(DataSource.class, () -> database)
          .withPropertyValues("roomscanner.event.planning.enabled=true")
          .run(
              context -> {
                assertThat(context).hasSingleBean(SuggestionPlanningConfiguration.class);
                org.awaitility.Awaitility.await()
                    .untilAsserted(
                        () ->
                            assertThat(
                                    sql.sql("SELECT status FROM regional_event_suggestion_job")
                                        .query(String.class)
                                        .list())
                                .containsExactly("SCHEDULED"));
              });
    } finally {
      database.shutdown();
    }
  }
}
