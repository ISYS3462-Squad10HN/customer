package io.roomscanner.customer.identity.config;

import io.roomscanner.customer.identity.adapters.out.image.WebpAvatarConverter;
import io.roomscanner.customer.identity.adapters.out.jdbc.JdbcAccountDirectory;
import io.roomscanner.customer.identity.adapters.out.jdbc.JdbcAvatars;
import io.roomscanner.customer.identity.adapters.out.jdbc.JdbcMovableAccounts;
import io.roomscanner.customer.identity.adapters.out.jdbc.JdbcMoveJournal;
import io.roomscanner.customer.identity.adapters.out.jdbc.JdbcPhoneClaims;
import io.roomscanner.customer.identity.adapters.out.jdbc.JdbcProfiles;
import io.roomscanner.customer.identity.application.AccountMoveService;
import io.roomscanner.customer.identity.application.AvatarService;
import io.roomscanner.customer.identity.application.CustomerProfileService;
import io.roomscanner.customer.identity.application.ProfilePorts.AccountMoves;
import io.roomscanner.customer.identity.application.RegistrationPorts.Identifier;
import io.roomscanner.customer.identity.application.SignInPorts.RouteCache;
import io.roomscanner.customer.identity.config.IdentityRegistrationConfiguration.IdentityDatabases;
import io.roomscanner.customer.identity.domain.ShardId;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.util.EnumMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.BiConsumer;
import javax.sql.DataSource;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * Phone changes (#102) and account moves (#97) must still settle after the public profile is
 * switched off. Recovery needs only the registration databases and scheduler. ProfileController
 * gates HTTP access separately.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "roomscanner.identity.registration.enabled", havingValue = "true")
class CustomerProfileConfiguration {
  // A request ends within seconds, because every store call is cut off (IdentityDatabases).
  private static final Duration SETTLE_AFTER = Duration.ofMinutes(2);
  // Sooner, because nobody can sign in to an account whose move stopped halfway.
  private static final Duration SETTLE_MOVE_AFTER = Duration.ofSeconds(30);
  // Long enough for a page to load it. The page asks for the profile again to get a new link.
  private static final Duration AVATAR_LINK = Duration.ofMinutes(5);

  /** Without sign-in no route is cached, so there is nothing to forget either. */
  @Bean
  AccountMoveService accountMoveService(
      IdentityDatabases databases, ObjectProvider<RouteCache> routes) {
    RouteCache cache = routes.getIfAvailable();
    return createMoves(
        databases.directory, databases.shards, cache == null ? (type, key) -> {} : cache::forget);
  }

  static AccountMoveService createMoves(
      DataSource directory,
      Map<ShardId, DataSource> shardSources,
      BiConsumer<Identifier, String> forgetRoute) {
    var accounts = JdbcClient.create(directory);
    var transactions = IdentityRegistrationConfiguration.transactions(directory);
    Map<ShardId, JdbcMovableAccounts> shards = new EnumMap<>(ShardId.class);
    shardSources.forEach(
        (id, source) ->
            shards.put(
                id,
                new JdbcMovableAccounts(
                    new JdbcTemplate(source),
                    IdentityRegistrationConfiguration.transactions(source))));
    return new AccountMoveService(
        new JdbcMoveJournal(accounts, transactions),
        new JdbcAccountDirectory(accounts, transactions),
        shards::get,
        forgetRoute,
        UUID::randomUUID,
        Clock.systemUTC(),
        SETTLE_MOVE_AFTER);
  }

  @Bean
  CustomerProfileService customerProfileService(
      IdentityDatabases databases,
      IdentityRegistrationProperties properties,
      AccountMoveService moves) {
    return create(databases.directory, databases.shards, properties, moves);
  }

  static CustomerProfileService create(
      DataSource directory,
      Map<ShardId, DataSource> shardSources,
      IdentityRegistrationProperties properties,
      AccountMoves moves) {
    var accounts = JdbcClient.create(directory);
    var transactions = IdentityRegistrationConfiguration.transactions(directory);
    Map<ShardId, JdbcProfiles> shards = new EnumMap<>(ShardId.class);
    shardSources.forEach(
        (id, source) ->
            shards.put(
                id,
                new JdbcProfiles(
                    JdbcClient.create(source),
                    IdentityRegistrationConfiguration.transactions(source))));
    return new CustomerProfileService(
        new JdbcAccountDirectory(accounts, transactions),
        new JdbcPhoneClaims(accounts, transactions),
        shards::get,
        moves,
        IdentityRegistrationConfiguration.sealer(properties, new SecureRandom()),
        UUID::randomUUID,
        Clock.systemUTC(),
        SETTLE_AFTER);
  }

  /** The portal serves the pictures itself, at the same origin as the links in its mails. */
  @Bean
  AvatarService avatarService(
      IdentityDatabases databases,
      IdentityRegistrationProperties properties,
      @Value("${roomscanner.identity.mail.portal-origin:#{null}}") String portalOrigin) {
    var directory = databases.directory;
    var accounts =
        new JdbcAccountDirectory(
            JdbcClient.create(directory),
            IdentityRegistrationConfiguration.transactions(directory));
    Map<ShardId, JdbcAvatars> shards = new EnumMap<>(ShardId.class);
    databases.shards.forEach(
        (id, source) ->
            shards.put(
                id,
                new JdbcAvatars(
                    JdbcClient.create(source),
                    IdentityRegistrationConfiguration.transactions(source))));
    return new AvatarService(
        accounts,
        shards::get,
        new WebpAvatarConverter(),
        IdentityRegistrationConfiguration.sealer(properties, new SecureRandom()),
        Clock.systemUTC(),
        portalOrigin == null || portalOrigin.isBlank() ? null : portalOrigin,
        AVATAR_LINK);
  }

  @Bean
  ProfileRecovery profileRecovery(CustomerProfileService profiles, AccountMoveService moves) {
    return new ProfileRecovery(profiles, moves);
  }

  /**
   * Settles account moves and phone changes that a crash or an outage left halfway. Moves come
   * first, because a phone number can only be settled in an account that has arrived.
   */
  static final class ProfileRecovery {
    private final CustomerProfileService profiles;
    private final AccountMoveService moves;

    ProfileRecovery(CustomerProfileService profiles, AccountMoveService moves) {
      this.profiles = profiles;
      this.moves = moves;
    }

    @Scheduled(fixedDelayString = "PT1M")
    void settle() {
      moves.settleUnfinished(50);
      profiles.settleUnfinished(50);
    }
  }
}
