package io.roomscanner.customer.commerce;

import com.zaxxer.hikari.HikariDataSource;
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import java.io.IOException;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.transaction.support.TransactionTemplate;

public abstract class CommerceDatabaseTest {
  static final EmbeddedPostgres POSTGRES = start();
  private static HikariDataSource pool;
  protected final JdbcTemplate jdbc = new JdbcTemplate(pool);
  protected final TransactionTemplate tx =
      new TransactionTemplate(new DataSourceTransactionManager(jdbc.getDataSource()));

  @BeforeAll
  static void connect() {
    pool = new HikariDataSource();
    pool.setDataSource(POSTGRES.getPostgresDatabase());
    pool.setMaximumPoolSize(6);
    pool.setMinimumIdle(1);
  }

  @AfterAll
  static void disconnect() {
    // Isolate Spring contexts using different payment modes from earlier class fixtures.
    new JdbcTemplate(pool)
        .execute(
            "truncate table "
                + new JdbcTemplate(pool)
                    .queryForObject(
                        "select string_agg(quote_ident(tablename), ',') from pg_tables where schemaname='public' and tablename like 'commerce_%' and tablename <> 'commerce_database_identity'",
                        String.class)
                + " restart identity cascade");
    new JdbcTemplate(pool).execute("drop table if exists commerce_database_identity");
    pool.close();
  }

  private static EmbeddedPostgres start() {
    try {
      var pg = EmbeddedPostgres.builder().setServerConfig("listen_addresses", "127.0.0.1").start();
      new ResourceDatabasePopulator(
              new ClassPathResource("db/commerce/V1__booking.sql"),
              new ClassPathResource("db/commerce/V2__payments.sql"),
              new ClassPathResource("db/commerce/V3__relay.sql"),
              new ClassPathResource("db/commerce/V4__provider_name.sql"),
              new ClassPathResource("db/commerce/V5__partner_fixture.sql"),
              new ClassPathResource("db/commerce/V6__capture_time.sql"),
              new ClassPathResource("db/commerce/V7__capture_recovery.sql"),
              new ClassPathResource("db/commerce/V8__partner_manual_finality.sql"),
              new ClassPathResource("db/commerce/V9__refund_check_order.sql"),
              new ClassPathResource("db/commerce/V10__card_attempts.sql"),
              new ClassPathResource("db/commerce/V11__decline_reason.sql"),
              new ClassPathResource("db/commerce/V12__unique_owner_action.sql"),
              new ClassPathResource("db/commerce/V13__booking_dispatch_attempt.sql"))
          .execute(pg.getPostgresDatabase());
      return pg;
    } catch (IOException e) {
      throw new IllegalStateException("Could not start isolated test database", e);
    }
  }

  @BeforeEach
  void cleanDatabase() {
    // This data source always belongs to the ephemeral instance above.
    String tables =
        jdbc.queryForObject(
            "select string_agg(quote_ident(tablename), ',') from pg_tables where schemaname='public' and tablename like 'commerce_%' and tablename <> 'commerce_database_identity'",
            String.class);
    jdbc.execute("truncate table " + tables + " restart identity cascade");
  }
}
