package io.roomscanner.customer.identity.config;

import static io.roomscanner.customer.identity.config.IdentityRegistrationConfigurationTest.KEY;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.roomscanner.customer.identity.IdentityServiceApplication;
import io.roomscanner.customer.identity.adapters.out.jdbc.H2Stores;
import io.roomscanner.customer.identity.domain.ShardId;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import javax.sql.DataSource;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import org.springframework.boot.availability.AvailabilityChangeEvent;
import org.springframework.boot.availability.ReadinessState;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ApplicationListener;
import org.springframework.context.ConfigurableApplicationContext;

/** Starts the real application on databases with and without every migration (#97). */
class MigrationCheckTest {
  final H2Stores stores = new H2Stores();
  final List<Object> states = new CopyOnWriteArrayList<>();

  private ConfigurableApplicationContext start(String shardB) {
    ApplicationListener<AvailabilityChangeEvent<?>> listener =
        event -> states.add(event.getState());
    return new SpringApplicationBuilder(IdentityServiceApplication.class)
        .listeners(listener)
        .run(
            "--server.port=0",
            "--spring.autoconfigure.exclude="
                + "org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration",
            "--roomscanner.identity.registration.enabled=true",
            "--roomscanner.identity.sealing-key=" + KEY,
            "--roomscanner.identity.directory.url=" + url(stores.directorySource),
            "--roomscanner.identity.shards.a.url=" + url(stores.shardSources.get(ShardId.A)),
            "--roomscanner.identity.shards.b.url=" + shardB);
  }

  private static String url(DataSource source) {
    return ((JdbcDataSource) source).getURL();
  }

  @Test
  void theServiceNeverBecomesReadyWithoutAMigration() {
    stores.shardSql(ShardId.B).sql("DROP TABLE account_move_fence").update();

    assertThatThrownBy(() -> start(url(stores.shardSources.get(ShardId.B))).close())
        .hasStackTraceContaining("A migration of db/shard was not applied");

    assertThat(states).doesNotContain(ReadinessState.ACCEPTING_TRAFFIC);
  }

  @Test
  void theServiceBecomesReadyWithEveryMigration() {
    try (var service = start(url(stores.shardSources.get(ShardId.B)))) {
      assertThat(service.isRunning()).isTrue();
      assertThat(states).contains(ReadinessState.ACCEPTING_TRAFFIC);
    }
  }

  /** The customers of the other shard still need it. */
  @Test
  void aShardThatIsDownDoesNotStopTheService() {
    try (var service = start("jdbc:h2:tcp://127.0.0.1:1/down")) {
      assertThat(service.isRunning()).isTrue();
      assertThat(states).contains(ReadinessState.ACCEPTING_TRAFFIC);
    }
  }
}
