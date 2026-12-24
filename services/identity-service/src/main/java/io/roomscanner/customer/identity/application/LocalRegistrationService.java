package io.roomscanner.customer.identity.application;

import io.roomscanner.customer.identity.application.RegistrationFailure.Kind;
import io.roomscanner.customer.identity.application.RegistrationPorts.AbandonedRegistration;
import io.roomscanner.customer.identity.application.RegistrationPorts.AccountDirectory;
import io.roomscanner.customer.identity.application.RegistrationPorts.AccountMail;
import io.roomscanner.customer.identity.application.RegistrationPorts.AccountRoute;
import io.roomscanner.customer.identity.application.RegistrationPorts.AccountShards;
import io.roomscanner.customer.identity.application.RegistrationPorts.ActivationOutcome;
import io.roomscanner.customer.identity.application.RegistrationPorts.ActivationToken;
import io.roomscanner.customer.identity.application.RegistrationPorts.Conflict;
import io.roomscanner.customer.identity.application.RegistrationPorts.Fate;
import io.roomscanner.customer.identity.application.RegistrationPorts.Identifier;
import io.roomscanner.customer.identity.application.RegistrationPorts.MailPurpose;
import io.roomscanner.customer.identity.application.RegistrationPorts.NewAccount;
import io.roomscanner.customer.identity.application.RegistrationPorts.OutboxMail;
import io.roomscanner.customer.identity.application.RegistrationPorts.PasswordHasher;
import io.roomscanner.customer.identity.application.RegistrationPorts.PendingMail;
import io.roomscanner.customer.identity.application.RegistrationPorts.SecretSealer;
import io.roomscanner.customer.identity.domain.RegistrationForm;
import io.roomscanner.customer.identity.domain.RegistrationPolicy;
import io.roomscanner.customer.identity.domain.RegistrationPolicy.ValidRegistration;
import io.roomscanner.customer.identity.domain.ShardId;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Local registration and activation (CP-REG-S01–S04, M01–M04, U03).
 *
 * <p>The directory and the account shards are separate databases, so registration is a recoverable
 * three-step workflow: reserve the identifiers in the directory, create the pending account with
 * its token and outbox mail in the selected shard, then commit the route.
 *
 * <p>The shard's registration fence decides every uncertain case. The writer claims CREATED with
 * the account; recovery claims ABANDONED; only one can win. A reservation is released only after
 * ABANDONED wins, so a committed account never loses its route and a slow writer can never create
 * an account whose identifiers were given to someone else. When the shard cannot answer, the
 * reservation stays in place until a later registration of the same identifier settles it.
 */
public final class LocalRegistrationService {
  private static final Logger LOG = Logger.getLogger(LocalRegistrationService.class.getName());
  // The latest current date anywhere on Earth, so no real birthday is "in the future".
  private static final ZoneOffset LATEST_ZONE = ZoneOffset.ofHours(14);

  public record Registered(UUID customerId, boolean activationEmailSent) {}

  public record Settings(Duration activationTtl, Duration staleReservation) {
    public Settings {
      if (activationTtl.isNegative() || activationTtl.isZero()) {
        throw new IllegalArgumentException("Activation links must have a positive lifetime");
      }
      if (staleReservation.isNegative() || staleReservation.isZero()) {
        throw new IllegalArgumentException("Stale reservation age must be positive");
      }
    }
  }

  private final AccountDirectory directory;
  private final AccountShards shards;
  private final PasswordHasher hasher;
  private final SecretSealer sealer;
  private final AccountMail mail;
  private final ActivationTokens tokens;
  private final Supplier<UUID> ids;
  private final Clock clock;
  private final Settings settings;

  public LocalRegistrationService(
      AccountDirectory directory,
      AccountShards shards,
      PasswordHasher hasher,
      SecretSealer sealer,
      AccountMail mail,
      ActivationTokens tokens,
      Supplier<UUID> ids,
      Clock clock,
      Settings settings) {
    this.directory = Objects.requireNonNull(directory);
    this.shards = Objects.requireNonNull(shards);
    this.hasher = Objects.requireNonNull(hasher);
    this.sealer = Objects.requireNonNull(sealer);
    this.mail = Objects.requireNonNull(mail);
    this.tokens = Objects.requireNonNull(tokens);
    this.ids = Objects.requireNonNull(ids);
    this.clock = Objects.requireNonNull(clock);
    this.settings = Objects.requireNonNull(settings);
  }

  /**
   * Registers a pending local account in the shard chosen from its country of residence.
   *
   * @throws RegistrationPolicy.Invalid for invalid fields (400)
   * @throws RegistrationFailure EMAIL_TAKEN or PHONE_TAKEN (409), or UNAVAILABLE (503)
   */
  public Registered register(RegistrationForm form) {
    Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
    ValidRegistration valid = RegistrationPolicy.check(form, LocalDate.ofInstant(now, LATEST_ZONE));
    // Hash before touching any store, so a slow hash never holds a reservation open.
    String passwordHash = hasher.hash(valid.password());
    byte[] passport = valid.passportNumber() == null ? null : sealer.seal(valid.passportNumber());

    UUID customerId = ids.get();
    ShardId shard = valid.shard();
    reserve(customerId, shard, valid, now);

    String token = tokens.issue(shard);
    UUID messageId = ids.get();
    var account =
        new NewAccount(
            customerId,
            valid.emailKey(),
            valid.dialCode(),
            valid.phoneNumber(),
            valid.countryOfResidence(),
            valid.birthday(),
            passport,
            passwordHash,
            now);
    try {
      shards
          .shard(shard)
          .createPending(
              account,
              new ActivationToken(ActivationTokens.hash(token), now.plus(settings.activationTtl())),
              new OutboxMail(messageId, valid.email(), sealer.seal(token)));
    } catch (AbandonedRegistration ex) {
      // Recovery won the fence and has released, or will release, this reservation.
      throw new RegistrationFailure(Kind.UNAVAILABLE, ex);
    } catch (RuntimeException ex) {
      // The write may or may not have committed (a lost acknowledgement looks the same).
      if (!settledAsCreated(shard, customerId)) {
        throw new RegistrationFailure(Kind.UNAVAILABLE, ex);
      }
    }

    try {
      directory.commit(customerId);
    } catch (RuntimeException ex) {
      // The account is durable. Its reserved route still points at the right shard, and the next
      // conflict on these identifiers commits it after checking the shard.
      LOG.log(Level.WARNING, "Route commit deferred for a new account", ex);
    }
    return new Registered(
        customerId, deliver(shard, messageId, MailPurpose.ACTIVATION, valid.email(), token));
  }

  /**
   * Activates the account that owns the token. Repeating an activation never changes state.
   *
   * @throws RegistrationFailure MALFORMED_TOKEN (400), TOKEN_GONE (410) or UNAVAILABLE (503)
   */
  public void activate(String token) {
    ShardId shard =
        ActivationTokens.shardOf(token)
            .orElseThrow(() -> new RegistrationFailure(Kind.MALFORMED_TOKEN));
    ActivationOutcome outcome;
    try {
      outcome =
          shards.shard(shard).consumeActivation(ActivationTokens.hash(token), clock.instant());
    } catch (RuntimeException ex) {
      throw new RegistrationFailure(Kind.UNAVAILABLE, ex);
    }
    if (outcome != ActivationOutcome.ACTIVATED) {
      throw new RegistrationFailure(Kind.TOKEN_GONE);
    }
  }

  /**
   * Queues a new activation link for a pending account (CP-REG-S03). The caller learns nothing
   * about the account: unknown, active and pending emails all return normally. Delivery is left to
   * {@link #retryPendingMail}, so a slow mail provider does not reveal a pending account either.
   *
   * @throws RegistrationPolicy.Invalid for an invalid email (400)
   * @throws RegistrationFailure UNAVAILABLE (503) when the directory is down, which is the same for
   *     every email
   */
  public void resendActivation(String email) {
    String emailKey = RegistrationPolicy.requireEmailKey(email);
    Optional<AccountRoute> route;
    try {
      route = directory.locate(emailKey);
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
          .replaceActivation(
              route.get().customerId(),
              new ActivationToken(ActivationTokens.hash(token), now.plus(settings.activationTtl())),
              new OutboxMail(ids.get(), emailKey, sealer.seal(token)),
              now);
    } catch (RuntimeException ex) {
      // Only a known email reaches a shard, so reporting this outage would reveal the account. The
      // previous link is unchanged and the customer can ask again.
      LOG.log(Level.WARNING, "Activation resend was not queued in shard " + shard, ex);
    }
  }

  /**
   * Delivers queued activation and password reset mail whose link still works. Returns how many
   * were delivered. An expired link is never sent; the customer asks for a new one.
   */
  public int retryPendingMail(int limitPerShard) {
    int delivered = 0;
    for (ShardId shard : ShardId.values()) {
      try {
        var store = shards.shard(shard);
        for (PendingMail pending : store.pendingMail(limitPerShard, clock.instant())) {
          String token = sealer.open(pending.sealedToken());
          if (deliver(shard, pending.messageId(), pending.purpose(), pending.recipient(), token)) {
            delivered++;
          }
        }
      } catch (RuntimeException ex) {
        // One unavailable shard must not stop delivery from the other.
        LOG.log(Level.WARNING, "Account mail retry skipped shard " + shard, ex);
      }
    }
    return delivered;
  }

  private void reserve(UUID customerId, ShardId shard, ValidRegistration valid, Instant now) {
    // One retry is enough: a second conflict is a real, current claim.
    for (int attempt = 0; attempt < 2; attempt++) {
      Optional<Conflict> conflict;
      try {
        conflict = directory.reserve(customerId, shard, valid.emailKey(), valid.phoneKey(), now);
      } catch (RuntimeException ex) {
        throw new RegistrationFailure(Kind.UNAVAILABLE, ex);
      }
      if (conflict.isEmpty()) {
        return;
      }
      if (!recoveredStaleClaim(conflict.get(), now)) {
        throw taken(conflict.get().identifier());
      }
    }
    throw new RegistrationFailure(Kind.UNAVAILABLE);
  }

  /** Returns true if the conflicting claim was an abandoned reservation and has been released. */
  private boolean recoveredStaleClaim(Conflict conflict, Instant now) {
    boolean stale =
        !conflict.committed()
            && !conflict.reservedAt().isAfter(now.minus(settings.staleReservation()));
    if (!stale) {
      // Committed, or another registration of the same identifier is still in progress.
      return false;
    }
    try {
      if (shards.shard(conflict.ownerShard()).settle(conflict.ownerId(), now) == Fate.CREATED) {
        // The account was created but its route commit was lost: finish it, keep the conflict.
        directory.commit(conflict.ownerId());
        return false;
      }
      // ABANDONED won, so no writer can still create this account.
      return directory.release(conflict.ownerId());
    } catch (RuntimeException ex) {
      throw new RegistrationFailure(Kind.UNAVAILABLE, ex);
    }
  }

  /**
   * Settles a write with an unknown outcome. Returns true if the account exists; releases the
   * reservation if it never will; leaves it reserved if the shard cannot answer.
   */
  private boolean settledAsCreated(ShardId shard, UUID customerId) {
    Fate fate;
    try {
      fate = shards.shard(shard).settle(customerId, clock.instant());
    } catch (RuntimeException ex) {
      LOG.log(Level.WARNING, "Registration outcome unknown; the reservation stays in place", ex);
      return false;
    }
    if (fate == Fate.CREATED) {
      return true;
    }
    releaseQuietly(customerId);
    return false;
  }

  private boolean deliver(
      ShardId shard, UUID messageId, MailPurpose purpose, String recipient, String token) {
    var store = shards.shard(shard);
    UUID claim = UUID.randomUUID();
    boolean sent;
    try {
      // The immediate registration path competes with scheduled retries on every replica.
      if (!store.claimMail(messageId, claim, clock.instant())) return false;
    } catch (RuntimeException unavailable) {
      LOG.warning("Could not claim account mail. Leaving it pending.");
      return false;
    }
    try {
      sent = mail.send(purpose, recipient, token);
    } catch (RuntimeException ex) {
      LOG.log(Level.WARNING, "Account mail delivery failed; it stays pending", ex);
      sent = false;
    }
    try {
      if (sent) {
        store.markSent(messageId, claim, clock.instant());
      } else {
        store.recordFailedAttempt(messageId, claim);
      }
    } catch (RuntimeException ex) {
      // The mail stays pending, so the relay may resend the same link. That is harmless: the
      // token is identical and works once.
      LOG.log(Level.WARNING, "Could not record the account mail outcome", ex);
    }
    return sent;
  }

  private void releaseQuietly(UUID customerId) {
    try {
      directory.release(customerId);
    } catch (RuntimeException ex) {
      // Left reserved; the fence already says ABANDONED, so stale recovery will release it.
      LOG.log(Level.WARNING, "Could not release a failed registration reservation", ex);
    }
  }

  private static RegistrationFailure taken(Identifier identifier) {
    return new RegistrationFailure(
        identifier == Identifier.EMAIL ? Kind.EMAIL_TAKEN : Kind.PHONE_TAKEN);
  }
}
