package io.roomscanner.customer.identity.application;

import io.roomscanner.customer.identity.application.RegistrationPorts.Identifier;
import io.roomscanner.customer.identity.application.SessionPorts.SessionOpener;
import io.roomscanner.customer.identity.application.SignInPorts.CredentialStores;
import io.roomscanner.customer.identity.application.SignInPorts.Credentials;
import io.roomscanner.customer.identity.application.SignInPorts.IssuedToken;
import io.roomscanner.customer.identity.application.SignInPorts.LocalSignIn;
import io.roomscanner.customer.identity.application.SignInPorts.LoginAttempts;
import io.roomscanner.customer.identity.application.SignInPorts.PasswordVerifier;
import io.roomscanner.customer.identity.application.SignInPorts.Route;
import io.roomscanner.customer.identity.application.SignInPorts.RouteCache;
import io.roomscanner.customer.identity.application.SignInPorts.RouteDirectory;
import io.roomscanner.customer.identity.application.SignInPorts.SessionIdentity;
import io.roomscanner.customer.identity.domain.RegistrationPolicy;
import io.roomscanner.customer.identity.domain.ShardId;
import java.time.Clock;
import java.time.Duration;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Local sign-in with email or phone and password (CP-LOGIN-S01, M01, M02, U03, U04; #77).
 *
 * <ul>
 *   <li>Routing: the identifier is looked up in the route cache, then in the directory on a miss.
 *       Only the routed shard is queried, and the shard's own identifier must match, so a route
 *       never grants access. An account that has moved (#97) is found through the directory.
 *   <li>Lockout: five failures within 60 seconds lock the account for 15 minutes, counted per
 *       account across email and phone. A lock blocks even the right password, including one that
 *       starts while the password is being verified. It ends on its own.
 *   <li>Disclosure: an unknown identifier and a wrong password give the same answer, after the same
 *       password-hash work. Activation status is revealed only after the right password.
 *   <li>Outages: a route-cache outage falls back to the directory. A directory, shard or lockout
 *       store outage fails closed with UNAVAILABLE and never grants access.
 * </ul>
 */
public final class LocalSignInService implements LocalSignIn {
  private static final Logger LOG = Logger.getLogger(LocalSignInService.class.getName());

  /** What the customer typed. Exactly one identifier is set. */
  public record SignInRequest(String email, String dialCode, String phoneNumber, String password) {
    public static SignInRequest byEmail(String email, String password) {
      return new SignInRequest(email, null, null, password);
    }

    public static SignInRequest byPhone(String dialCode, String number, String password) {
      return new SignInRequest(null, dialCode, number, password);
    }

    @Override
    public String toString() {
      return "SignInRequest[" + (email != null ? "email" : "phone") + "]";
    }
  }

  /** The tokens and identity of a new or refreshed session. */
  public record SignedIn(
      IssuedToken accessToken, IssuedToken refreshToken, SessionIdentity identity) {}

  private record Located(ShardId shard, Credentials account) {}

  private final RouteCache cache;
  private final RouteDirectory directory;
  private final CredentialStores shards;
  private final PasswordVerifier passwords;
  private final Supplier<String> decoyHash;
  private final LoginAttempts attempts;
  private final SessionOpener sessions;
  private final Clock clock;

  /**
   * @param decoyHash a hash of a random password in the production format, verified for unknown
   *     identifiers so they cost the same time as a wrong password
   */
  public LocalSignInService(
      RouteCache cache,
      RouteDirectory directory,
      CredentialStores shards,
      PasswordVerifier passwords,
      Supplier<String> decoyHash,
      LoginAttempts attempts,
      SessionOpener sessions,
      Clock clock) {
    this.cache = Objects.requireNonNull(cache);
    this.directory = Objects.requireNonNull(directory);
    this.shards = Objects.requireNonNull(shards);
    this.passwords = Objects.requireNonNull(passwords);
    this.decoyHash = Objects.requireNonNull(decoyHash);
    this.attempts = Objects.requireNonNull(attempts);
    this.sessions = Objects.requireNonNull(sessions);
    this.clock = Objects.requireNonNull(clock);
  }

  @Override
  public SignedIn signIn(SignInRequest request) {
    Identifier type;
    String key;
    boolean hasPhone = request.dialCode() != null || request.phoneNumber() != null;
    if (request.email() != null && !hasPhone && RegistrationPolicy.isEmail(request.email())) {
      type = Identifier.EMAIL;
      key = RegistrationPolicy.normalizeEmail(request.email());
    } else if (request.email() == null
        && RegistrationPolicy.isPhone(request.dialCode(), request.phoneNumber())) {
      type = Identifier.PHONE;
      key = RegistrationPolicy.phoneKey(request.dialCode(), request.phoneNumber());
    } else {
      throw rejectAfterDecoy(request.password());
    }
    if (request.password() == null || request.password().isEmpty()) {
      throw SignInFailure.rejected();
    }

    Located located = locate(type, key).orElseThrow(() -> rejectAfterDecoy(request.password()));
    Credentials account = located.account();

    var now = clock.instant();
    Optional<Duration> lock = guarded(() -> attempts.lockedFor(account.customerId(), now));
    if (lock.isPresent()) {
      throw SignInFailure.locked(lock.get());
    }
    if (!passwords.matches(request.password(), account.passwordHash())) {
      Optional<Duration> locked = guarded(() -> attempts.recordFailure(account.customerId(), now));
      throw locked.map(SignInFailure::locked).orElseGet(SignInFailure::rejected);
    }
    // Verifying a password takes time, and concurrent failures may have locked the account since.
    Optional<Duration> lockedMeanwhile =
        guarded(() -> attempts.confirmSuccess(account.customerId(), clock.instant()));
    if (lockedMeanwhile.isPresent()) {
      throw SignInFailure.locked(lockedMeanwhile.get());
    }
    if (!account.status().allowsPasswordLogin()) {
      throw SignInFailure.notActivated();
    }
    var identity = new SessionIdentity(account.customerId(), account.role(), account.email());
    try {
      return sessions.open(located.shard(), identity, account.passwordHash(), now);
    } catch (SessionFailure ex) {
      // The password was changed while it was being verified, so it is now the wrong one.
      throw ex.kind() == SessionFailure.Kind.UNAUTHENTICATED
          ? SignInFailure.rejected()
          : SignInFailure.unavailable(ex);
    } catch (RuntimeException ex) {
      throw SignInFailure.unavailable(ex);
    }
  }

  /** The account for the identifier, read from its routed shard only. */
  private Optional<Located> locate(Identifier type, String key) {
    Optional<Route> cached = cachedRoute(type, key);
    SignInFailure outage = null;
    try {
      Optional<Located> account = cached.flatMap(route -> read(route, type, key));
      if (account.isPresent() && !account.get().account().moving()) {
        return account;
      }
    } catch (SignInFailure ex) {
      // The account may have moved away from the shard that is down (#97).
      outage = ex;
    }
    if (cached.isPresent()) {
      // A stale entry, or an account that is moving: the directory is authoritative.
      forgetQuietly(type, key);
    }
    Supplier<Optional<Route>> lookup = () -> guarded(() -> directory.find(type, key));
    Optional<Route> first = lookup.get();
    if (first.isEmpty()) {
      return Optional.empty();
    }
    if (outage != null && first.equals(cached)) {
      // The account is still there, and a second try would only wait for the same shard again.
      throw outage;
    }
    try {
      return MovingAccounts.follow(
          first.get(),
          lookup,
          route -> {
            rememberQuietly(type, key, route);
            return read(route, type, key);
          },
          Optional::isEmpty);
    } catch (AccountMoving ex) {
      throw SignInFailure.unavailable(ex);
    }
  }

  private Optional<Located> read(Route route, Identifier type, String key) {
    return guarded(() -> shards.shard(route.shard()).credentials(route.customerId()))
        .filter(
            account -> key.equals(type == Identifier.EMAIL ? account.email() : account.phoneKey()))
        .map(account -> new Located(route.shard(), account));
  }

  private Optional<Route> cachedRoute(Identifier type, String key) {
    try {
      return cache.find(type, key);
    } catch (RuntimeException ex) {
      LOG.log(Level.WARNING, "Route cache unavailable; using the directory", ex);
      return Optional.empty();
    }
  }

  private void rememberQuietly(Identifier type, String key, Route route) {
    try {
      cache.remember(type, key, route);
    } catch (RuntimeException ex) {
      LOG.log(Level.FINE, "Could not cache a route", ex);
    }
  }

  private void forgetQuietly(Identifier type, String key) {
    try {
      cache.forget(type, key);
    } catch (RuntimeException ex) {
      LOG.log(Level.FINE, "Could not drop a stale route", ex);
    }
  }

  private SignInFailure rejectAfterDecoy(String password) {
    passwords.matches(password == null ? "" : password, decoyHash.get());
    return SignInFailure.rejected();
  }

  private static <T> T guarded(Supplier<T> call) {
    try {
      return call.get();
    } catch (RuntimeException ex) {
      throw SignInFailure.unavailable(ex);
    }
  }
}
