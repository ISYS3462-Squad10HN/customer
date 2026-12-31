package io.roomscanner.customer.identity.adapters.out.jdbc;

import io.roomscanner.customer.identity.adapters.out.image.WebpAvatarConverter;
import io.roomscanner.customer.identity.application.AccountMoveService;
import io.roomscanner.customer.identity.application.AvatarService;
import io.roomscanner.customer.identity.application.RegistrationPorts.SecretSealer;
import io.roomscanner.customer.identity.domain.ShardId;
import java.time.Clock;
import java.time.Duration;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.h2.jdbcx.JdbcDataSource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * One directory and two shard databases built from the owned migrations, in order. The default
 * constructor uses H2's PostgreSQL mode; {@link #using} accepts real PostgreSQL schemas.
 */
public final class H2Stores {
  public static final List<String> DIRECTORY_MIGRATIONS =
      List.of(
          "db/directory/V1__account_directory.sql",
          "db/directory/V2__phone_change.sql",
          "db/directory/V3__migration_journal.sql");
  public static final List<String> SHARD_MIGRATIONS =
      List.of(
          "db/shard/V1__customer_account.sql",
          "db/shard/V2__registration_fence.sql",
          "db/shard/V3__outbox_token.sql",
          "db/shard/V4__refresh_session.sql",
          "db/shard/V5__sso_identity.sql",
          "db/shard/V6__account_mail_claim.sql",
          "db/shard/V7__account_move.sql",
          "db/shard/V8__avatar.sql");

  public final DataSource directorySource;
  public final Map<ShardId, DataSource> shardSources = new EnumMap<>(ShardId.class);
  public final JdbcAccountDirectory directory;
  public final Map<ShardId, JdbcAccountShard> shards = new EnumMap<>(ShardId.class);
  public final JdbcPhoneClaims phoneClaims;
  public final Map<ShardId, JdbcProfiles> profiles = new EnumMap<>(ShardId.class);
  public final Map<ShardId, JdbcAvatars> avatars = new EnumMap<>(ShardId.class);
  public final JdbcMoveJournal moveJournal;
  public final Map<ShardId, JdbcMovableAccounts> movable = new EnumMap<>(ShardId.class);

  public H2Stores() {
    this(H2Stores::h2);
  }

  private H2Stores(Supplier<DataSource> databases) {
    this(
        migrate(databases.get(), DIRECTORY_MIGRATIONS),
        Map.of(
            ShardId.A,
            migrate(databases.get(), SHARD_MIGRATIONS),
            ShardId.B,
            migrate(databases.get(), SHARD_MIGRATIONS)));
  }

  private H2Stores(DataSource directorySource, Map<ShardId, DataSource> shardSources) {
    this.directorySource = directorySource;
    directory =
        new JdbcAccountDirectory(JdbcClient.create(directorySource), transactions(directorySource));
    phoneClaims = new JdbcPhoneClaims(directorySql(), transactions(directorySource));
    moveJournal = new JdbcMoveJournal(directorySql(), transactions(directorySource));
    for (ShardId shard : ShardId.values()) {
      DataSource source = shardSources.get(shard);
      this.shardSources.put(shard, source);
      shards.put(shard, new JdbcAccountShard(JdbcClient.create(source), transactions(source)));
      profiles.put(shard, new JdbcProfiles(JdbcClient.create(source), transactions(source)));
      avatars.put(shard, new JdbcAvatars(JdbcClient.create(source), transactions(source)));
      movable.put(shard, new JdbcMovableAccounts(new JdbcTemplate(source), transactions(source)));
    }
  }

  /** Stores on empty databases supplied by the caller, such as PostgreSQL schemas. */
  public static H2Stores using(DataSource directory, Map<ShardId, DataSource> shards) {
    migrate(directory, DIRECTORY_MIGRATIONS);
    shards.values().forEach(shard -> migrate(shard, SHARD_MIGRATIONS));
    return new H2Stores(directory, shards);
  }

  /** Stores on databases that are in use already, like another instance of the service. */
  public static H2Stores joining(DataSource directory, Map<ShardId, DataSource> shards) {
    return new H2Stores(directory, shards);
  }

  /** Moves accounts between these shards. No sign-in route is cached here. */
  public AccountMoveService moves(Clock clock) {
    return new AccountMoveService(
        moveJournal,
        directory,
        movable::get,
        (type, key) -> {},
        UUID::randomUUID,
        clock,
        Duration.ofSeconds(30));
  }

  /** Pictures in these shards, with the real converter. */
  public AvatarService avatarService(SecretSealer sealer, Clock clock) {
    return new AvatarService(
        directory,
        avatars::get,
        new WebpAvatarConverter(),
        sealer,
        clock,
        "https://portal.example",
        Duration.ofMinutes(5));
  }

  /** Whether the shard has the account, open or frozen. */
  public boolean has(ShardId shard, UUID customerId) {
    return shardSql(shard)
            .sql("SELECT COUNT(*) FROM customer_account WHERE customer_id = :id")
            .param("id", customerId)
            .query(Integer.class)
            .single()
        == 1;
  }

  public JdbcClient directorySql() {
    return JdbcClient.create(directorySource);
  }

  public JdbcClient shardSql(ShardId shard) {
    return JdbcClient.create(shardSources.get(shard));
  }

  private static DataSource h2() {
    var source = new JdbcDataSource();
    source.setURL(
        "jdbc:h2:mem:"
            + UUID.randomUUID()
            + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000");
    return source;
  }

  private static DataSource migrate(DataSource source, List<String> scripts) {
    for (String script : scripts) {
      new ResourceDatabasePopulator(new ClassPathResource(script)).execute(source);
    }
    return source;
  }

  private static TransactionTemplate transactions(DataSource source) {
    return new TransactionTemplate(new DataSourceTransactionManager(source));
  }
}
