package io.roomscanner.customer.identity.adapters.out.jdbc;

import io.roomscanner.customer.identity.domain.ShardId;
import java.util.EnumMap;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.h2.jdbcx.JdbcDataSource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.transaction.support.TransactionTemplate;

/** One directory and two shard databases in H2's PostgreSQL mode, using the owned migrations. */
public final class H2Stores {
  public final DataSource directorySource;
  public final Map<ShardId, DataSource> shardSources = new EnumMap<>(ShardId.class);
  public final JdbcAccountDirectory directory;
  public final Map<ShardId, JdbcAccountShard> shards = new EnumMap<>(ShardId.class);

  public H2Stores() {
    directorySource = database("db/directory/V1__account_directory.sql");
    directory =
        new JdbcAccountDirectory(JdbcClient.create(directorySource), transactions(directorySource));
    for (ShardId shard : ShardId.values()) {
      DataSource source = database("db/shard/V1__customer_account.sql");
      shardSources.put(shard, source);
      shards.put(shard, new JdbcAccountShard(JdbcClient.create(source), transactions(source)));
    }
  }

  public JdbcClient directorySql() {
    return JdbcClient.create(directorySource);
  }

  public JdbcClient shardSql(ShardId shard) {
    return JdbcClient.create(shardSources.get(shard));
  }

  private static DataSource database(String script) {
    var source = new JdbcDataSource();
    source.setURL(
        "jdbc:h2:mem:"
            + UUID.randomUUID()
            + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000");
    new ResourceDatabasePopulator(new ClassPathResource(script)).execute(source);
    return source;
  }

  private static TransactionTemplate transactions(DataSource source) {
    return new TransactionTemplate(new DataSourceTransactionManager(source));
  }
}
