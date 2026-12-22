package io.roomscanner.customer.identity.application;

import io.roomscanner.customer.identity.domain.ShardId;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Storage and delivery ports used by local registration and activation. */
public final class RegistrationPorts {
  private RegistrationPorts() {}

  /** Login identifier types in the directory. SSO keys exist only for SSO accounts (#20). */
  public enum Identifier {
    EMAIL,
    PHONE,
    SSO
  }

  /** Another route already holds one of the requested identifiers. */
  public record Conflict(
      Identifier identifier,
      UUID ownerId,
      ShardId ownerShard,
      boolean committed,
      Instant reservedAt) {}

  /** Where an account lives. */
  public record AccountRoute(UUID customerId, ShardId shard) {}

  /** The directory that maps login identifiers to account shards. Never stores personal data. */
  public interface AccountDirectory {
    /**
     * Atomically creates a reserved route and claims both identifiers. Returns the first conflict
     * instead when either identifier is already claimed, leaving nothing behind.
     */
    Optional<Conflict> reserve(
        UUID customerId, ShardId shard, String emailKey, String phoneKey, Instant now);

    /** Removes the reservation once the account exists in the shard. Idempotent. */
    void commit(UUID customerId);

    /**
     * Finds the shard that may hold this email's account. A reserved route is included, so the
     * shard must still confirm that the account exists.
     */
    Optional<AccountRoute> locate(String emailKey);

    /** Deletes the route and its identifiers only while it is still reserved. */
    boolean release(UUID customerId);
  }

  public record NewAccount(
      UUID customerId,
      String email,
      String dialCode,
      String phoneNumber,
      String countryOfResidence,
      LocalDate birthday,
      byte[] passportNumberSealed,
      String passwordHash,
      Instant createdAt) {

    @Override
    public String toString() {
      return "NewAccount[customerId=" + customerId + "]";
    }
  }

  public record ActivationToken(String hash, Instant expiresAt) {}

  public record OutboxMail(UUID messageId, String recipient, byte[] sealedToken) {}

  /** Which message a queued link belongs to. The names are the stored token purposes. */
  public enum MailPurpose {
    ACTIVATION,
    PASSWORD_RESET
  }

  public record PendingMail(
      UUID messageId, MailPurpose purpose, String recipient, byte[] sealedToken, int attempts) {}

  public enum ActivationOutcome {
    ACTIVATED,
    GONE
  }

  /** Which side of the registration fence won for one customer ID. */
  public enum Fate {
    /** The pending account was written; its route must be committed. */
    CREATED,
    /** Recovery won: the account was not written and never will be. */
    ABANDONED
  }

  /** Recovery already abandoned this registration, so the shard wrote nothing. */
  public static final class AbandonedRegistration extends RuntimeException {
    private static final long serialVersionUID = 1L;

    public AbandonedRegistration() {
      super("Registration was abandoned before the account was written");
    }
  }

  /** One account shard. Each method is a single local transaction. */
  public interface AccountShard {
    /**
     * Claims the fence as CREATED and inserts the pending account, its activation token and its
     * outbox mail, all in one transaction.
     *
     * @throws AbandonedRegistration when recovery already claimed this customer ID; nothing written
     */
    void createPending(NewAccount account, ActivationToken token, OutboxMail mail);

    /**
     * Decides the fate of a registration whose outcome is unknown. Claims ABANDONED unless the
     * writer already claimed CREATED, waiting for an in-flight writer to finish first. Idempotent.
     */
    Fate settle(UUID customerId, Instant now);

    /**
     * Consumes an unused, unexpired activation token and activates its account in one transaction.
     * A used, expired or unknown token is GONE and changes nothing.
     */
    ActivationOutcome consumeActivation(String tokenHash, Instant now);

    /**
     * Replaces the activation link of a pending local account and queues its message, in one
     * transaction that takes turns with activation. Every earlier unused link stops working. Does
     * nothing when a message with a usable link is already queued, or when the account is missing,
     * active or has another email.
     *
     * @return true when a new message was queued
     */
    boolean replaceActivation(UUID customerId, ActivationToken token, OutboxMail mail, Instant now);

    /** Unsent messages whose link still works at the given time. */
    List<PendingMail> pendingMail(int limit, Instant now);

    /** True if this message is still unsent and its link still works at the given time. */
    boolean isDeliverable(UUID messageId, Instant now);

    /** Clears the sealed token so the raw token is no longer stored. */
    void markSent(UUID messageId, Instant now);

    void recordFailedAttempt(UUID messageId);
  }

  @FunctionalInterface
  public interface AccountShards {
    AccountShard shard(ShardId id);
  }

  @FunctionalInterface
  public interface PasswordHasher {
    String hash(String rawPassword);
  }

  /** Authenticated encryption for values stored at rest, such as passport numbers. */
  public interface SecretSealer {
    byte[] seal(String plain);

    String open(byte[] sealed);
  }

  @FunctionalInterface
  public interface AccountMail {
    /**
     * Hands the delivery intent of one link to the delivery channel. Notification owns templates
     * and channel adapters (architecture/notification-boundary.md). Returns true once accepted.
     *
     * @return false, or throw, to leave the mail pending for a later retry
     */
    boolean send(MailPurpose purpose, String recipient, String token);
  }
}
