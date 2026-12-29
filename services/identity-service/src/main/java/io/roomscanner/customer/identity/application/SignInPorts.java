package io.roomscanner.customer.identity.application;

import io.roomscanner.customer.identity.application.RegistrationPorts.Identifier;
import io.roomscanner.customer.identity.domain.AccountStatus;
import io.roomscanner.customer.identity.domain.ShardId;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/** Routing, credential, lockout and token ports used by local sign-in (#77). */
public final class SignInPorts {
  private SignInPorts() {}

  /** Inbound port for password sign-in, implemented by {@link LocalSignInService}. */
  @FunctionalInterface
  public interface LocalSignIn {
    /**
     * @throws SignInFailure REJECTED (401), NOT_ACTIVATED (403), LOCKED (423) or UNAVAILABLE (503)
     */
    LocalSignInService.SignedIn signIn(LocalSignInService.SignInRequest request);
  }

  /** Where an account lives. A route is never proof of identity (CP-LOGIN-U04). */
  public record Route(UUID customerId, ShardId shard) {}

  /** Fast identifier-to-shard map (CP-LOGIN-U04). Any method may throw when the cache is down. */
  public interface RouteCache {
    Optional<Route> find(Identifier type, String key);

    void remember(Identifier type, String key, Route route);

    void forget(Identifier type, String key);
  }

  /** The authoritative directory. Returns committed routes only. */
  @FunctionalInterface
  public interface RouteDirectory {
    Optional<Route> find(Identifier type, String key);
  }

  /**
   * What one shard stores for password sign-in.
   *
   * @param moving the account is on its way between the shards (#97), so this copy counts only if
   *     the directory names its shard
   */
  public record Credentials(
      UUID customerId,
      String email,
      String phoneKey,
      String passwordHash,
      AccountStatus status,
      String role,
      boolean moving) {

    @Override
    public String toString() {
      return "Credentials[customerId=" + customerId + ", status=" + status + "]";
    }
  }

  /** Reads credentials from one shard by primary key. */
  @FunctionalInterface
  public interface CredentialStore {
    Optional<Credentials> credentials(UUID customerId);
  }

  @FunctionalInterface
  public interface CredentialStores {
    CredentialStore shard(ShardId id);
  }

  @FunctionalInterface
  public interface PasswordVerifier {
    boolean matches(String rawPassword, String hash);
  }

  /**
   * Account-level failed-attempt window and lock (CP-LOGIN-M02), shared by email and phone. Every
   * method throws when the store is down, so sign-in fails closed instead of skipping the lock.
   */
  public interface LoginAttempts {
    /** The remaining lock, if the account is locked now. */
    Optional<Duration> lockedFor(UUID customerId, Instant now);

    /** Records a failure. Returns the new lock if this failure locked the account. */
    Optional<Duration> recordFailure(UUID customerId, Instant now);

    /**
     * The last check before a right password is accepted. In one atomic step it returns the active
     * lock and leaves it in place, or, if there is none, resets the failure count. A failure that
     * locks the account while the password is being verified is therefore never missed.
     */
    Optional<Duration> confirmSuccess(UUID customerId, Instant now);

    /** Removes the lock and the failure count after the owner has reset the password. */
    void clear(UUID customerId);
  }

  /** Identity carried by an access token (CP-LOGIN-M01). */
  /**
   * Who a session belongs to. {@code provider} is set only for an SSO account, so the access token
   * can carry the provider-derived identity (#20).
   */
  public record SessionIdentity(
      UUID customerId, String role, String email, SsoPorts.ProviderIdentity provider) {
    public SessionIdentity(UUID customerId, String role, String email) {
      this(customerId, role, email, null);
    }
  }

  public record IssuedToken(String value, Duration lifetime) {
    @Override
    public String toString() {
      return "IssuedToken[lifetime=" + lifetime + "]";
    }
  }

  public interface AccessTokens {
    /**
     * @param sessionId shared by every access token of one sign-in, so sign-out can revoke them all
     * @param sessionEnd the token never outlives this, even when its normal lifetime is longer
     */
    IssuedToken issue(SessionIdentity identity, UUID sessionId, Instant now, Instant sessionEnd);

    /** The claims of an intact, unexpired token. Revocation is checked separately. */
    Optional<SessionPorts.AccessClaims> read(String token, Instant now);
  }
}
