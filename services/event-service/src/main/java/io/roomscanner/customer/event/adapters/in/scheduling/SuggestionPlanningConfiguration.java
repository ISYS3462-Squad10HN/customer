package io.roomscanner.customer.event.adapters.in.scheduling;

import io.roomscanner.customer.event.adapters.out.postgres.JdbcSuggestionPlanner;
import java.time.Instant;
import javax.sql.DataSource;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.support.TransactionTemplate;

@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnProperty(name = "roomscanner.event.planning.enabled", havingValue = "true")
class SuggestionPlanningConfiguration {
  private final JdbcSuggestionPlanner planner;

  SuggestionPlanningConfiguration(DataSource dataSource) {
    planner =
        new JdbcSuggestionPlanner(
            JdbcClient.create(dataSource),
            new TransactionTemplate(new DataSourceTransactionManager(dataSource)));
  }

  @Scheduled(fixedDelayString = "${roomscanner.event.planning.delay-ms:1000}")
  void planPending() {
    for (int i = 0; i < 25; i++) {
      if (!planner.planNext(Instant.now())) break;
    }
  }
}
