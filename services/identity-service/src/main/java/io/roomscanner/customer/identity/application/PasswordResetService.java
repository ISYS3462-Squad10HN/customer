package io.roomscanner.customer.identity.application;

import io.roomscanner.customer.identity.application.PasswordResetPorts.ConfirmFailure;
import io.roomscanner.customer.identity.application.PasswordResetPorts.PasswordChange;
import io.roomscanner.customer.identity.application.PasswordResetPorts.PasswordReset;
import io.roomscanner.customer.identity.application.PasswordResetPorts.PasswordResetStores;
import io.roomscanner.customer.identity.application.RegistrationFailure.Kind;
import io.roomscanner.customer.identity.application.RegistrationPorts.AccountRoute;
import io.roomscanner.customer.identity.application.RegistrationPorts.ActivationToken;
import io.roomscanner.customer.identity.application.RegistrationPorts.OutboxMail;
import io.roomscanner.customer.identity.application.RegistrationPorts.PasswordHasher;
import io.roomscanner.customer.identity.application.RegistrationPorts.SecretSealer;
import io.roomscanner.customer.identity.application.SessionPorts.RevokedIds;
import io.roomscanner.customer.identity.application.SignInPorts.LoginAttempts;
import io.roomscanner.customer.identity.domain.FieldIssue;
import io.roomscanner.customer.identity.domain.RegistrationPolicy;
import io.roomscanner.customer.identity.domain.ShardId;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Password reset by email (#19). Asking for a link changes nothing, so a stranger can neither
 * unlock an account nor sign its owner out; only using the link does. The message is delivered from
 * the outbox by {@link LocalRegistrationService#retryPendingMail}.
 */
public final class PasswordResetService implements PasswordReset {
  private static final Logger LOG = Logger.getLogger(PasswordResetService.class.getName());

  private final Function<String, Optional<AccountRoute>> directory;
  private final PasswordResetStores shards;
  private final PasswordHasher hasher;
  private final SecretSealer sealer;
  private final ActivationTokens tokens;
  private final LoginAttempts attempts;
  private final RevokedIds revoked;
  private final Supplier<UUID> ids;
  private final Clock clock;
  private final Settings settings;

  /**
   * @param linkTtl how long a reset link works
   * @param accessTtl access token lifetime, which decides how long a revocation is kept
   */
  public record Settings(Duration linkTtl, Duration accessTtl) {
    public Settings {
      if (!linkTtl.isPositive() || !accessTtl.isPositive()) {
        throw new IllegalArgumentException("Password reset lifetimes must be positive");
      }
    }
  }

  /**
   * @param directory finds the shard that may hold an email's account
   */
  public PasswordResetService(
      Function<String, Optional<AccountRoute>> directory,
      PasswordResetStores shards,
      PasswordHasher hasher,
      SecretSealer sealer,
      ActivationTokens tokens,
      LoginAttempts attempts,
      RevokedIds revoked,
      Supplier<UUID> ids,
      Clock clock,
      Settings settings) {
    this.directory = Objects.requireNonNull(directory);
    this.shards = Objects.requireNonNull(shards);
    this.hasher = Objects.requireNonNull(hasher);
    this.sealer = Objects.requireNonNull(sealer);
    this.tokens = Objects.requireNonNull(tokens);
    this.attempts = Objects.requireNonNull(attempts);
    this.revoked = Objects.requireNonNull(revoked);
    this.ids = Objects.requireNonNull(ids);
    this.clock = Objects.requireNonNull(clock);
    this.settings = Objects.requireNonNull(settings);
  }

  @Override
  public void request(String email) {
    String emailKey = RegistrationPolicy.requireEmailKey(email);
    Optional<AccountRoute> route;
    try {
      route = directory.apply(emailKey);
    } catch (RuntimeException ex) {
      throw new RegistrationFailure(Kind.UNAVAILABLE, ex);
    }
    if (route.isEmpty()) {
      return;
    }
    ShardId shard = route.get().shard();
    Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
    String token = tokens.issue(shard);
    try {
      shards
          .shard(shard)
          .queue(
              route.get().customerId(),
              new ActivationToken(ActivationTokens.hash(token), now.plus(settings.linkTtl())),
              new OutboxMail(ids.get(), emailKey, sealer.seal(token)),
              now);
    } catch (RuntimeException ex) {
      // Only a known email reaches a shard, so reporting this outage would reveal the account.
      LOG.log(Level.WARNING, "Password reset was not queued in shard " + shard, ex);
    }
  }

  @Override
  public void confirm(String token, String password, String repeatPassword) {
    Optional<ShardId> shard = ActivationTokens.shardOf(token);
    List<FieldIssue> issues = new ArrayList<>();
    if (shard.isEmpty()) {
      issues.add(new FieldIssue("token", "This password reset link is not valid"));
    }
    issues.addAll(RegistrationPolicy.passwordIssues(password, repeatPassword));
    if (!issues.isEmpty()) {
      throw new RegistrationPolicy.Invalid(issues);
    }
    // Hash first, so a slow hash never holds the account lock.
    String passwordHash = hasher.hash(password);
    boolean changed;
    try {
      changed = complete(shard.get(), ActivationTokens.hash(token), passwordHash);
    } catch (ConfirmFailure ex) {
      LOG.log(Level.WARNING, "Password reset failed in shard " + shard.get(), ex);
      throw ex;
    }
    if (!changed) {
      throw new RegistrationFailure(Kind.TOKEN_GONE);
    }
  }

  /**
   * A link always belongs to the shard that issued it. If the account is leaving that shard (#97),
   * this waits a moment to see whether the link ends with the move.
   */
  private boolean complete(ShardId shard, String tokenHash, String passwordHash) {
    try {
      return MovingAccounts.follow(
          shard,
          () -> Optional.of(shard),
          id -> shards.shard(id).complete(tokenHash, passwordHash, clock, this::beforeCommit),
          changed -> !changed);
    } catch (AccountMoving ex) {
      // The link was valid each time, and nothing was changed.
      throw new ConfirmFailure(true, ex);
    }
  }

  private void beforeCommit(PasswordChange change) {
    // Both before the commit: if Redis is down the link is not used up, and the customer is never
    // told that old sessions ended while they still work. A failure after either write keeps its
    // effect; neither write is undone.
    if (!change.sessions().isEmpty()) {
      revoked.revoke(
          change.sessions(), settings.accessTtl().plus(SessionService.REVOCATION_MARGIN));
    }
    attempts.clear(change.customerId());
  }
}
