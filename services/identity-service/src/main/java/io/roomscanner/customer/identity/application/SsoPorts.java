package io.roomscanner.customer.identity.application;

import io.roomscanner.customer.identity.application.RegistrationPorts.Conflict;
import io.roomscanner.customer.identity.application.RegistrationPorts.Fate;
import io.roomscanner.customer.identity.application.RegistrationPorts.Identifier;
import io.roomscanner.customer.identity.application.SignInPorts.Route;
import io.roomscanner.customer.identity.domain.AccountStatus;
import io.roomscanner.customer.identity.domain.ShardId;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** Ports for SSO registration and sign-in (#20, CP-REG-U01–U03, CP-LOGIN-U01–U02). */
public final class SsoPorts {
  private SsoPorts() {}

  /** Providers in the contract's {@code SsoProvider} enum. */
  public enum Provider {
    GOOGLE;

    /** The path value, for example {@code google}. */
    public String key() {
      return name().toLowerCase(Locale.ROOT);
    }

    public static Optional<Provider> fromKey(String key) {
      for (Provider provider : values()) {
        if (provider.key().equals(key)) {
          return Optional.of(provider);
        }
      }
      return Optional.empty();
    }
  }

  /**
   * The identity a provider vouched for. The email is the provider's verified address; it is not
   * checked against the local email rule (CP-REG-U03).
   */
  public record ProviderIdentity(String issuer, String subject, String email, String name) {
    /** The directory key: one account per issuer and subject. */
    public String directoryKey() {
      return issuer + "|" + subject;
    }

    @Override
    public String toString() {
      return "ProviderIdentity[issuer=" + issuer + "]";
    }
  }

  /** One configured provider. Implementations talk to the provider over TLS only. */
  public interface IdentityProvider {
    Provider provider();

    /** The provider's consent page for this state, nonce and PKCE S256 challenge. */
    URI authorizationUrl(String state, String nonce, String codeChallenge);

    /**
     * Redeems the authorization code and returns the verified identity.
     *
     * @throws SsoFailure DENIED for a refused code or an identity that fails a check, or
     *     UNAVAILABLE when the provider cannot be reached
     */
    ProviderIdentity exchange(String code, String codeVerifier, String nonce);
  }

  /**
   * Sign-in attempts that a callback has used, shared by every Identity instance. Clearing the
   * browser's cookie is not enough, because a copy of it still opens.
   */
  @FunctionalInterface
  public interface UsedAttempts {
    /**
     * Claims an attempt for one callback.
     *
     * @return false if a callback has already claimed it
     */
    boolean claim(String state, Duration lifetime);
  }

  /** The three SSO steps, as the HTTP adapter sees them. */
  public interface SsoFlow {
    SsoService.Started start(String provider, String returnTo);

    SsoService.Completion complete(String provider, String code, String state, String stateCookie);

    LocalSignInService.SignedIn register(SsoService.Registration registration);
  }

  /** The directory operations SSO needs. */
  public interface SsoDirectory {
    Optional<Conflict> reserve(
        UUID customerId, ShardId shard, Map<Identifier, String> keys, Instant now);

    void commit(UUID customerId);

    boolean release(UUID customerId);

    Optional<Route> find(Identifier type, String key);
  }

  public record NewSsoAccount(
      UUID customerId,
      String email,
      String dialCode,
      String phoneNumber,
      String countryOfResidence,
      LocalDate birthday,
      byte[] passportNumberSealed,
      Provider provider,
      ProviderIdentity identity,
      Instant createdAt) {

    @Override
    public String toString() {
      return "NewSsoAccount[customerId=" + customerId + "]";
    }
  }

  public record SsoAccount(
      UUID customerId,
      String role,
      String email,
      AccountStatus status,
      ProviderIdentity identity) {}

  /** The SSO side of one account shard. */
  public interface SsoAccounts {
    /**
     * Writes an active, passwordless account and its provider identity behind the registration
     * fence.
     *
     * @throws RegistrationPorts.AbandonedRegistration if recovery already claimed this account
     */
    void createActive(NewSsoAccount account);

    Fate settle(UUID customerId, Instant now);

    /** Whether this shard holds the account, whatever its status or sign-in method. */
    boolean exists(UUID customerId);

    /** The account only if it is an SSO account with exactly this provider identity. */
    Optional<SsoAccount> ssoAccount(UUID customerId, String issuer, String subject);
  }

  @FunctionalInterface
  public interface SsoAccountShards {
    SsoAccounts shard(ShardId id);
  }
}
