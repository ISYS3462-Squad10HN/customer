package io.roomscanner.customer.identity.config;

import com.zaxxer.hikari.HikariDataSource;
import io.roomscanner.customer.identity.adapters.out.crypto.AesGcmSecretSealer;
import io.roomscanner.customer.identity.adapters.out.crypto.Argon2PasswordHasher;
import io.roomscanner.customer.identity.adapters.out.jdbc.JdbcAccountDirectory;
import io.roomscanner.customer.identity.adapters.out.jdbc.JdbcAccountShard;
import io.roomscanner.customer.identity.adapters.out.jdbc.JdbcMigrations;
import io.roomscanner.customer.identity.adapters.out.jdbc.JdbcPasswordResets;
import io.roomscanner.customer.identity.adapters.out.jdbc.JdbcRefreshSessions;
import io.roomscanner.customer.identity.adapters.out.mail.SmtpAccountMail;
import io.roomscanner.customer.identity.adapters.out.mail.UnconfiguredAccountMail;
import io.roomscanner.customer.identity.adapters.out.redis.RedisLoginAttempts;
import io.roomscanner.customer.identity.adapters.out.redis.RedisRevokedIds;
import io.roomscanner.customer.identity.adapters.out.redis.RedisRouteCache;
import io.roomscanner.customer.identity.adapters.out.redis.RedisUsedAttempts;
import io.roomscanner.customer.identity.adapters.out.sso.GoogleIdentityProvider;
import io.roomscanner.customer.identity.adapters.out.token.JweAccessTokens;
import io.roomscanner.customer.identity.application.ActivationTokens;
import io.roomscanner.customer.identity.application.CircuitBreaker;
import io.roomscanner.customer.identity.application.LocalRegistrationService;
import io.roomscanner.customer.identity.application.LocalSignInService;
import io.roomscanner.customer.identity.application.PasswordResetService;
import io.roomscanner.customer.identity.application.RegistrationPorts.AccountMail;
import io.roomscanner.customer.identity.application.RegistrationPorts.AccountShard;
import io.roomscanner.customer.identity.application.SessionPorts.SessionOpener;
import io.roomscanner.customer.identity.application.SessionService;
import io.roomscanner.customer.identity.application.SignInPorts.CredentialStore;
import io.roomscanner.customer.identity.application.SignInPorts.RouteCache;
import io.roomscanner.customer.identity.application.SsoPorts.IdentityProvider;
import io.roomscanner.customer.identity.application.SsoService;
import io.roomscanner.customer.identity.config.IdentityRegistrationProperties.Database;
import io.roomscanner.customer.identity.domain.ShardId;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.LongSupplier;
import java.util.logging.Level;
import java.util.logging.Logger;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import javax.sql.DataSource;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Opt-in wiring for local registration. Off by default so the service keeps starting without its
 * databases (CONTEXT.md: health stays independent of undeployed dependencies). The data sources are
 * not exposed as beans, so Spring Boot's single-DataSource auto-configuration is unaffected.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "roomscanner.identity.registration.enabled", havingValue = "true")
@EnableConfigurationProperties(IdentityRegistrationProperties.class)
@EnableScheduling
class IdentityRegistrationConfiguration {
  private static final Logger LOG =
      Logger.getLogger(IdentityRegistrationConfiguration.class.getName());
  // Shorter than an activation link, because this one opens an account that is already in use.
  private static final Duration PASSWORD_RESET_TTL = Duration.ofHours(1);

  /** Owns the connection pools and closes them on shutdown. */
  static final class IdentityDatabases implements AutoCloseable {
    private static final Duration CONNECTION_TIMEOUT = Duration.ofSeconds(3);
    private static final Duration VALIDATION_TIMEOUT = Duration.ofSeconds(2);
    private static final Duration STATEMENT_TIMEOUT = Duration.ofSeconds(3);
    private static final Duration SOCKET_TIMEOUT = Duration.ofSeconds(4);
    private final List<HikariDataSource> pools = new ArrayList<>();
    final DataSource directory;
    final Map<ShardId, DataSource> shards = new EnumMap<>(ShardId.class);

    IdentityDatabases(IdentityRegistrationProperties properties) {
      directory = pool("identity-directory", required(properties.directory(), "directory"));
      for (ShardId shard : ShardId.values()) {
        Database database = properties.shards().get(shard.name().toLowerCase(Locale.ROOT));
        shards.put(shard, pool("identity-shard-" + shard, required(database, "shards." + shard)));
      }
    }

    private HikariDataSource pool(String name, Database database) {
      var pool = new HikariDataSource();
      pool.setPoolName(name);
      pool.setJdbcUrl(database.url());
      pool.setUsername(database.username());
      pool.setPassword(database.password());
      // The default of 30 seconds would hold every request to a dead database that long.
      pool.setConnectionTimeout(CONNECTION_TIMEOUT.toMillis());
      pool.setValidationTimeout(VALIDATION_TIMEOUT.toMillis());
      if (database.url().startsWith("jdbc:postgresql:")) {
        // The limits above end once a connection is handed out. A slow query is cancelled by the
        // server; a server that stops answering is cut off by the socket timeout, a little later
        // so that the server's own answer wins when there is one. Without it a stalled query would
        // hold a circuit breaker's only probe forever.
        pool.addDataSourceProperty(
            "options", "-c statement_timeout=" + STATEMENT_TIMEOUT.toMillis());
        pool.addDataSourceProperty("socketTimeout", Long.toString(SOCKET_TIMEOUT.toSeconds()));
      }
      pools.add(pool);
      return pool;
    }

    private static Database required(Database database, String name) {
      if (database == null || database.url() == null || database.url().isBlank()) {
        throw new IllegalStateException("roomscanner.identity." + name + ".url is required");
      }
      return database;
    }

    /** A database that does not answer is left alone: the service also runs without one shard. */
    void requireMigrations() {
      check("directory", () -> JdbcMigrations.requireDirectory(directory));
      shards.forEach(
          (id, source) -> check("shard " + id, () -> JdbcMigrations.requireShard(source)));
    }

    private static void check(String name, Runnable requirement) {
      try {
        requirement.run();
      } catch (DataAccessException ex) {
        LOG.log(
            Level.WARNING,
            "Migrations of the Identity {0} were not checked: {1}",
            new Object[] {name, ex.getClass().getSimpleName()});
      }
    }

    @Override
    public void close() {
      pools.forEach(HikariDataSource::close);
    }
  }

  @Bean
  IdentityDatabases identityDatabases(IdentityRegistrationProperties properties) {
    return new IdentityDatabases(properties);
  }

  /**
   * The service becomes ready only after this. If a migration is missing it stops instead, so a
   * rollout keeps the version that still works.
   */
  @Bean
  ApplicationRunner migrationCheck(IdentityDatabases databases) {
    return arguments -> databases.requireMigrations();
  }

  @Bean
  LocalRegistrationService localRegistrationService(
      IdentityDatabases databases,
      IdentityRegistrationProperties properties,
      Environment environment) {
    return create(databases.directory, databases.shards, properties, accountMail(environment));
  }

  static AccountMail accountMail(Environment environment) {
    String key = "roomscanner.identity.mail.";
    if (!environment.getProperty(key + "enabled", Boolean.class, false)) {
      return new UnconfiguredAccountMail();
    }
    return SmtpAccountMail.create(
        environment.getRequiredProperty(key + "host"),
        environment.getProperty(key + "port", Integer.class, 587),
        environment.getRequiredProperty(key + "client-hostname"),
        environment.getRequiredProperty(key + "from"),
        environment.getRequiredProperty(key + "portal-origin"),
        environment.getProperty(key + "username"),
        environment.getProperty(key + "password"));
  }

  static LocalRegistrationService create(
      DataSource directory,
      Map<ShardId, DataSource> shardSources,
      IdentityRegistrationProperties properties) {
    return create(directory, shardSources, properties, new UnconfiguredAccountMail());
  }

  private static LocalRegistrationService create(
      DataSource directory,
      Map<ShardId, DataSource> shardSources,
      IdentityRegistrationProperties properties,
      AccountMail mail) {
    var random = new SecureRandom();
    Map<ShardId, AccountShard> shards = new EnumMap<>(ShardId.class);
    shardSources.forEach((id, source) -> shards.put(id, shard(source)));
    return new LocalRegistrationService(
        new JdbcAccountDirectory(JdbcClient.create(directory), transactions(directory)),
        shards::get,
        new Argon2PasswordHasher(),
        sealer(properties, random),
        mail,
        new ActivationTokens(random),
        UUID::randomUUID,
        Clock.systemUTC(),
        new LocalRegistrationService.Settings(
            properties.activationTtl(), properties.staleReservation()));
  }

  static AesGcmSecretSealer sealer(IdentityRegistrationProperties properties, SecureRandom random) {
    if (properties.sealingKey() == null || properties.sealingKey().isBlank()) {
      throw new IllegalStateException("roomscanner.identity.sealing-key is required");
    }
    return new AesGcmSecretSealer(Base64.getDecoder().decode(properties.sealingKey()), random);
  }

  private static JdbcAccountShard shard(DataSource source) {
    return new JdbcAccountShard(JdbcClient.create(source), transactions(source));
  }

  static TransactionTemplate transactions(DataSource source) {
    return new TransactionTemplate(new DataSourceTransactionManager(source));
  }

  /**
   * Local sign-in (#77), its session (#82) and password reset (#19). Needs the registration
   * databases, so it is only available when registration is enabled, plus the Identity Redis
   * (spring.data.redis.*) for routing, lockout and revocation.
   */
  @Configuration(proxyBeanMethods = false)
  @ConditionalOnProperty(name = "roomscanner.identity.sign-in.enabled", havingValue = "true")
  static class SignIn {
    /** Also used by an account move (#97), which has to forget the old routes. */
    @Bean
    RouteCache routeCache(IdentityRegistrationProperties properties, StringRedisTemplate redis) {
      return createRouteCache(properties, redis);
    }

    @Bean
    SessionService sessionService(
        IdentityDatabases databases,
        IdentityRegistrationProperties properties,
        StringRedisTemplate redis) {
      return createSessions(databases.directory, databases.shards, properties, redis);
    }

    @Bean
    LocalSignInService localSignInService(
        IdentityDatabases databases,
        IdentityRegistrationProperties properties,
        StringRedisTemplate redis,
        SessionService sessions) {
      return createSignIn(databases.directory, databases.shards, properties, redis, sessions);
    }

    @Bean
    PasswordResetService passwordResetService(
        IdentityDatabases databases,
        IdentityRegistrationProperties properties,
        StringRedisTemplate redis) {
      return createPasswordResets(databases.directory, databases.shards, properties, redis);
    }
  }

  /**
   * SSO registration and sign-in (#20). Needs sign-in, because an SSO account gets the same
   * session. Without a configured provider every SSO operation answers 503.
   */
  @Configuration(proxyBeanMethods = false)
  @ConditionalOnProperty(name = "roomscanner.identity.sso.enabled", havingValue = "true")
  @EnableConfigurationProperties(IdentitySsoProperties.class)
  static class Sso {
    @Bean
    SsoService ssoService(
        IdentityDatabases databases,
        IdentityRegistrationProperties properties,
        IdentitySsoProperties sso,
        StringRedisTemplate redis,
        SessionService sessions) {
      return createSso(databases.directory, databases.shards, properties, sso, redis, sessions);
    }
  }

  static SsoService createSso(
      DataSource directory,
      Map<ShardId, DataSource> shardSources,
      IdentityRegistrationProperties properties,
      IdentitySsoProperties sso,
      StringRedisTemplate redis,
      SessionOpener sessions) {
    var random = new SecureRandom();
    List<IdentityProvider> providers = new ArrayList<>();
    var google = sso.google();
    if (google.configured()) {
      providers.add(
          new GoogleIdentityProvider(
              new GoogleIdentityProvider.Settings(
                  google.clientId(), google.clientSecret(), google.redirectUri()),
              HttpClient.newBuilder()
                  .connectTimeout(Duration.ofSeconds(5))
                  .followRedirects(HttpClient.Redirect.NEVER)
                  .build(),
              Clock.systemUTC()));
    }
    Map<ShardId, JdbcAccountShard> shards = new EnumMap<>(ShardId.class);
    shardSources.forEach((id, source) -> shards.put(id, shard(source)));
    return new SsoService(
        providers,
        new JdbcAccountDirectory(JdbcClient.create(directory), transactions(directory)),
        shards::get,
        sessions,
        new RedisUsedAttempts(redis),
        sealer(properties, random),
        random,
        UUID::randomUUID,
        Clock.systemUTC(),
        new SsoService.Settings(
            Duration.ofMinutes(10), Duration.ofMinutes(10), properties.staleReservation()));
  }

  static PasswordResetService createPasswordResets(
      DataSource directory,
      Map<ShardId, DataSource> shardSources,
      IdentityRegistrationProperties properties,
      StringRedisTemplate redis) {
    var random = new SecureRandom();
    Map<ShardId, JdbcPasswordResets> shards = new EnumMap<>(ShardId.class);
    shardSources.forEach(
        (id, source) ->
            shards.put(
                id, new JdbcPasswordResets(JdbcClient.create(source), transactions(source))));
    return new PasswordResetService(
        new JdbcAccountDirectory(JdbcClient.create(directory), transactions(directory))::locate,
        shards::get,
        new Argon2PasswordHasher(),
        sealer(properties, random),
        new ActivationTokens(random),
        new RedisLoginAttempts(redis, RedisLoginAttempts.Settings.CONTRACT),
        new RedisRevokedIds(redis),
        UUID::randomUUID,
        Clock.systemUTC(),
        new PasswordResetService.Settings(PASSWORD_RESET_TTL, properties.session().accessTtl()));
  }

  static SessionService createSessions(
      DataSource directory,
      Map<ShardId, DataSource> shardSources,
      IdentityRegistrationProperties properties,
      StringRedisTemplate redis) {
    var session = properties.session();
    if (session.accessKey() == null || session.accessKey().isBlank()) {
      throw new IllegalStateException("roomscanner.identity.session.access-key is required");
    }
    var random = new SecureRandom();
    Map<ShardId, JdbcRefreshSessions> shards = new EnumMap<>(ShardId.class);
    shardSources.forEach(
        (id, source) ->
            shards.put(
                id, new JdbcRefreshSessions(JdbcClient.create(source), transactions(source))));
    return new SessionService(
        new JdbcAccountDirectory(JdbcClient.create(directory), transactions(directory)),
        shards::get,
        new RedisRevokedIds(redis),
        new JweAccessTokens(
            Base64.getDecoder().decode(session.accessKey()), session.accessTtl(), random),
        random,
        UUID::randomUUID,
        Clock.systemUTC(),
        new SessionService.Settings(
            session.accessTtl(), session.refreshTtl(), Duration.ofSeconds(10)));
  }

  private static CircuitBreaker breaker(String destination, LongSupplier nanoTime) {
    return new CircuitBreaker(destination, CircuitBreaker.Settings.LOGIN, nanoTime);
  }

  /** Login reads of each shard, each behind its own breaker. */
  static Map<ShardId, CredentialStore> credentialStores(
      Map<ShardId, DataSource> shardSources, LongSupplier nanoTime) {
    Map<ShardId, CredentialStore> stores = new EnumMap<>(ShardId.class);
    shardSources.forEach(
        (id, source) -> {
          var shard = shard(source);
          var breaker = breaker("shard " + id, nanoTime);
          stores.put(id, customer -> breaker.call(() -> shard.credentials(customer)));
        });
    return stores;
  }

  /** A key of its own, derived from the access key so that no extra secret is needed. */
  private static byte[] routeCacheSecret(IdentityRegistrationProperties properties) {
    try {
      Mac mac = Mac.getInstance("HmacSHA256");
      mac.init(
          new SecretKeySpec(
              Base64.getDecoder().decode(properties.session().accessKey()), "HmacSHA256"));
      return mac.doFinal("identity:route-cache:v1".getBytes(StandardCharsets.UTF_8));
    } catch (GeneralSecurityException ex) {
      throw new IllegalStateException("HMAC-SHA256 is unavailable", ex);
    }
  }

  private static RouteCache createRouteCache(
      IdentityRegistrationProperties properties, StringRedisTemplate redis) {
    return new RedisRouteCache(
        redis, properties.session().routeCacheTtl(), routeCacheSecret(properties));
  }

  static LocalSignInService createSignIn(
      DataSource directory,
      Map<ShardId, DataSource> shardSources,
      IdentityRegistrationProperties properties,
      StringRedisTemplate redis,
      SessionService sessions) {
    var random = new SecureRandom();
    var hasher = new Argon2PasswordHasher();
    byte[] decoy = new byte[32];
    random.nextBytes(decoy);
    String decoyHash = hasher.hash(Base64.getEncoder().encodeToString(decoy));
    var accounts = new JdbcAccountDirectory(JdbcClient.create(directory), transactions(directory));
    var directoryBreaker = breaker("directory", System::nanoTime);
    var shards = credentialStores(shardSources, System::nanoTime);
    return new LocalSignInService(
        createRouteCache(properties, redis),
        (type, key) -> directoryBreaker.call(() -> accounts.find(type, key)),
        shards::get,
        hasher::matches,
        () -> decoyHash,
        new RedisLoginAttempts(redis, RedisLoginAttempts.Settings.CONTRACT),
        sessions,
        Clock.systemUTC());
  }

  @Bean
  ActivationMailRelay activationMailRelay(LocalRegistrationService registration) {
    return new ActivationMailRelay(registration);
  }

  /** Retries pending activation and password reset mail. */
  static final class ActivationMailRelay {
    private final LocalRegistrationService registration;

    ActivationMailRelay(LocalRegistrationService registration) {
      this.registration = registration;
    }

    @Scheduled(fixedDelayString = "${roomscanner.identity.mail-retry-interval:PT1M}")
    void retry() {
      registration.retryPendingMail(50);
    }
  }
}
