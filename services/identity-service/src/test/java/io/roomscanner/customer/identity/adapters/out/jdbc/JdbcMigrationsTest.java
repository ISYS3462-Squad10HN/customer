package io.roomscanner.customer.identity.adapters.out.jdbc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.stream.Stream;
import javax.sql.DataSource;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

/** What the service asks of its databases before it becomes ready. */
class JdbcMigrationsTest {
  /** A new migration has to be added to {@link H2Stores} and to the check, or this fails. */
  @Test
  void aDatabaseNeedsEveryMigration() throws IOException {
    assertNeedsEach(
        "db/directory", H2Stores.DIRECTORY_MIGRATIONS, JdbcMigrations::requireDirectory);
    assertNeedsEach("db/shard", H2Stores.SHARD_MIGRATIONS, JdbcMigrations::requireShard);
  }

  private static void assertNeedsEach(
      String folder, List<String> migrations, Consumer<DataSource> check) throws IOException {
    Resource[] files =
        new PathMatchingResourcePatternResolver().getResources("classpath:" + folder + "/*.sql");
    assertThat(Stream.of(files).map(file -> folder + "/" + file.getFilename()))
        .containsExactlyInAnyOrderElementsOf(migrations);
    check.accept(databaseWith(migrations));
    for (String missing : migrations) {
      var others = migrations.stream().filter(migration -> !migration.equals(missing)).toList();
      assertThatThrownBy(() -> check.accept(databaseWith(others)))
          .as("without " + missing)
          .isInstanceOf(IllegalStateException.class)
          .hasMessage("A migration of " + folder + " was not applied");
    }
  }

  private static DataSource databaseWith(List<String> migrations) {
    var database = new JdbcDataSource();
    database.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1");
    var populator = new ResourceDatabasePopulator();
    migrations.forEach(migration -> populator.addScript(new ClassPathResource(migration)));
    // A later migration can need the one that is missing here.
    populator.setContinueOnError(true);
    populator.execute(database);
    return database;
  }

  @Test
  void aDatabaseThatDoesNotAnswerIsNotCalledIncomplete() {
    var down = new JdbcDataSource();
    down.setURL("jdbc:h2:tcp://127.0.0.1:1/down");

    assertThatThrownBy(() -> JdbcMigrations.requireShard(down))
        .isInstanceOf(DataAccessException.class);
  }
}
