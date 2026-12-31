package io.roomscanner.customer.identity.application;

import io.roomscanner.customer.identity.application.LocalSignInService.SignedIn;
import io.roomscanner.customer.identity.application.SignInPorts.SessionIdentity;
import io.roomscanner.customer.identity.domain.ShardId;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Refresh, sign-out and revocation ports (#82). */
public final class SessionPorts {
  private SessionPorts() {}

  /** Starts a session for an identity that has already been authenticated. */
  @FunctionalInterface
  public interface SessionOpener {
    /**
     * @param passwordHash the stored hash that the password was verified against
     * @throws SessionFailure UNAUTHENTICATED when the password has been changed since
     */
    SignedIn open(ShardId shard, SessionIdentity identity, String passwordHash, Instant now);
  }

  /** Inbound port for an existing session, implemented by {@link SessionService}. */
  public interface Sessions {
    /**
     * @throws SessionFailure UNAUTHENTICATED (401) or UNAVAILABLE (503)
     */
    SignedIn refresh(String refreshToken);

    /**
     * Returns only when the session is revoked everywhere.
     *
     * @throws SessionFailure UNAUTHENTICATED (401) or UNAVAILABLE (503)
     */
    void signOut(String accessToken);
  }

  /** Tells which customer sent a request, implemented by {@link SessionService}. */
  @FunctionalInterface
  public interface CustomerAuthenticator {
    /**
     * @throws SessionFailure UNAUTHENTICATED (401) for a token that is missing, expired or revoked,
     *     or UNAVAILABLE (503) when that cannot be checked
     */
    UUID authenticate(String accessToken);
  }

  /** Finds the shard that holds an account now, so sessions keep working after a shard move. */
  @FunctionalInterface
  public interface AccountLocator {
    Optional<ShardId> shardOf(UUID customerId);
  }

  /** One stored refresh token. A family is one sign-in and all its rotations. */
  public record RefreshSession(
      UUID sessionId, UUID customerId, String tokenHash, UUID familyId, Instant expiresAt) {}

  public enum RotationOutcome {
    /** The presented token was replaced by the successor. */
    ROTATED,
    /** Unknown, expired, just replaced, or the account cannot sign in. Nothing changed. */
    REJECTED,
    /** An old token came back. The whole family is now revoked. */
    REUSED
  }

  /**
   * @param identity the account's current identity, only when ROTATED
   * @param rotatedAt the time read under the lock, only when ROTATED; always before expiresAt
   * @param expiresAt when the family ends, only when ROTATED
   */
  public record Rotation(
      RotationOutcome outcome, SessionIdentity identity, Instant rotatedAt, Instant expiresAt) {
    public static Rotation of(RotationOutcome outcome) {
      return new Rotation(outcome, null, null, null);
    }
  }

  /**
   * Refresh sessions in one account shard. Each method is a single local transaction. The ones that
   * change something throw {@link AccountMoving} while the account moves to the other shard (#97).
   */
  public interface RefreshSessions {
    /**
     * Stores a new session, unless the account's password hash is no longer the verified one.
     *
     * @return false when nothing was stored, also because the account is not in this shard
     */
    boolean open(RefreshSession session, String passwordHash, Instant now);

    /** The family of a stored token, whatever its state. */
    Optional<UUID> familyOf(UUID customerId, String tokenHash);

    /**
     * Replaces the presented token with one successor that ends at the same time. Concurrent calls
     * for one customer take turns, so a token has at most one successor.
     *
     * @param clock read once the lock is held, so time spent waiting for it counts
     * @param grace how long after a rotation the old token is refused without ending the family
     */
    Rotation rotate(
        UUID customerId,
        String tokenHash,
        UUID successorId,
        String successorHash,
        Clock clock,
        Duration grace);

    /**
     * Revokes every token of the family. Idempotent; takes turns with {@link #rotate}.
     *
     * @return false when the account is not in this shard
     */
    boolean revokeFamily(UUID customerId, UUID familyId, Instant now);
  }

  @FunctionalInterface
  public interface RefreshSessionStores {
    RefreshSessions shard(ShardId id);
  }

  /**
   * Revoked access-token and session IDs (CP-LOGIN-M03/M04). Every method throws when the store is
   * down, so callers fail closed.
   */
  public interface RevokedIds {
    boolean anyRevoked(List<UUID> ids);

    void revoke(List<UUID> ids, Duration lifetime);
  }

  /** The verified content of an unexpired access token. Revocation is checked separately. */
  public record AccessClaims(UUID tokenId, UUID sessionId, UUID customerId) {}
}
