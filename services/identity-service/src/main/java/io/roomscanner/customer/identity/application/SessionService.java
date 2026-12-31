package io.roomscanner.customer.identity.application;

import io.roomscanner.customer.identity.application.LocalSignInService.SignedIn;
import io.roomscanner.customer.identity.application.SessionFailure.Kind;
import io.roomscanner.customer.identity.application.SessionPorts.AccessClaims;
import io.roomscanner.customer.identity.application.SessionPorts.AccountLocator;
import io.roomscanner.customer.identity.application.SessionPorts.CustomerAuthenticator;
import io.roomscanner.customer.identity.application.SessionPorts.RefreshSession;
import io.roomscanner.customer.identity.application.SessionPorts.RefreshSessionStores;
import io.roomscanner.customer.identity.application.SessionPorts.RefreshSessions;
import io.roomscanner.customer.identity.application.SessionPorts.RevokedIds;
import io.roomscanner.customer.identity.application.SessionPorts.Rotation;
import io.roomscanner.customer.identity.application.SessionPorts.RotationOutcome;
import io.roomscanner.customer.identity.application.SessionPorts.SessionOpener;
import io.roomscanner.customer.identity.application.SessionPorts.Sessions;
import io.roomscanner.customer.identity.application.SignInPorts.AccessTokens;
import io.roomscanner.customer.identity.application.SignInPorts.IssuedToken;
import io.roomscanner.customer.identity.application.SignInPorts.SessionIdentity;
import io.roomscanner.customer.identity.domain.ShardId;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Pattern;

/**
 * Application sessions: refresh rotation, sign-out and revocation (CP-LOGIN-M03, M04, U02; #82).
 *
 * <ul>
 *   <li>A refresh token is "{customer ID}.{32 random bytes}". The ID only routes the request
 *       through the directory; the random part is the secret, and only a hash of it is stored.
 *   <li>Every refresh replaces the token. The session still ends at a fixed time after sign-in, and
 *       no access token outlives it.
 *   <li>A replaced token that comes back ends the whole session, because it may have been stolen.
 *       Within a short grace period it is only refused, so two tabs refreshing together do not sign
 *       the customer out.
 *   <li>Sign-out revokes the refresh tokens first and the access tokens second. If either store
 *       does not answer the result is UNAVAILABLE, and the same request can be repeated.
 *   <li>Sessions move with their account (#97). A request that meets the move follows the account
 *       to its new shard, so the move never signs anyone out.
 * </ul>
 */
public final class SessionService implements SessionOpener, Sessions, CustomerAuthenticator {
  private static final Logger LOG = Logger.getLogger(SessionService.class.getName());
  private static final Pattern REFRESH_TOKEN =
      Pattern.compile("^([0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12})\\.[A-Za-z0-9_-]{43}$");
  // Covers a token issued by a request that was already running when the session was revoked.
  static final Duration REVOCATION_MARGIN = Duration.ofMinutes(1);

  /**
   * @param accessTtl access token lifetime; a revocation is kept a little longer than this
   * @param refreshTtl how long a session lasts after sign-in
   * @param reuseGrace see {@link SessionPorts.RefreshSessions#rotate}
   */
  public record Settings(Duration accessTtl, Duration refreshTtl, Duration reuseGrace) {
    public Settings {
      if (!accessTtl.isPositive() || refreshTtl.compareTo(accessTtl) <= 0) {
        throw new IllegalArgumentException("Refresh tokens must outlive access tokens");
      }
      if (reuseGrace.isNegative()) {
        throw new IllegalArgumentException("The reuse grace period must not be negative");
      }
    }
  }

  private final AccountLocator directory;
  private final RefreshSessionStores shards;
  private final RevokedIds revoked;
  private final AccessTokens accessTokens;
  private final SecureRandom random;
  private final Supplier<UUID> ids;
  private final Clock clock;
  private final Settings settings;

  public SessionService(
      AccountLocator directory,
      RefreshSessionStores shards,
      RevokedIds revoked,
      AccessTokens accessTokens,
      SecureRandom random,
      Supplier<UUID> ids,
      Clock clock,
      Settings settings) {
    this.directory = Objects.requireNonNull(directory);
    this.shards = Objects.requireNonNull(shards);
    this.revoked = Objects.requireNonNull(revoked);
    this.accessTokens = Objects.requireNonNull(accessTokens);
    this.random = Objects.requireNonNull(random);
    this.ids = Objects.requireNonNull(ids);
    this.clock = Objects.requireNonNull(clock);
    this.settings = Objects.requireNonNull(settings);
  }

  @Override
  public SignedIn open(ShardId shard, SessionIdentity identity, String passwordHash, Instant now) {
    UUID family = ids.get();
    String token = refreshToken(identity.customerId());
    // A whole second, like the exp claim, so both can end at exactly the same time.
    Instant expiresAt = now.plus(settings.refreshTtl()).truncatedTo(ChronoUnit.SECONDS);
    var session =
        new RefreshSession(
            ids.get(), identity.customerId(), ActivationTokens.hash(token), family, expiresAt);
    boolean opened =
        follow(
            identity.customerId(),
            shard,
            store -> store.open(session, passwordHash, now),
            stored -> !stored);
    if (!opened) {
      throw unauthenticated();
    }
    return new SignedIn(
        accessTokens.issue(identity, family, now, expiresAt),
        new IssuedToken(token, Duration.between(now, expiresAt)),
        identity);
  }

  @Override
  public SignedIn refresh(String refreshToken) {
    UUID customerId = customerOf(refreshToken).orElseThrow(SessionService::unauthenticated);
    String hash = ActivationTokens.hash(refreshToken);
    ShardId shard =
        guarded(() -> directory.shardOf(customerId)).orElseThrow(SessionService::unauthenticated);
    UUID family =
        guarded(
                () ->
                    follow(
                        customerId,
                        shard,
                        store -> store.familyOf(customerId, hash),
                        Optional::isEmpty))
            .orElseThrow(SessionService::unauthenticated);
    // Asked before rotating, so an outage of the revocation store never uses up the token.
    if (guarded(() -> revoked.anyRevoked(List.of(family)))) {
      throw unauthenticated();
    }

    String successor = refreshToken(customerId);
    Rotation rotation =
        guarded(
            () ->
                follow(
                    customerId,
                    shard,
                    store ->
                        store.rotate(
                            customerId,
                            hash,
                            ids.get(),
                            ActivationTokens.hash(successor),
                            clock,
                            settings.reuseGrace()),
                    answer -> answer.outcome() == RotationOutcome.REJECTED));
    return switch (rotation.outcome()) {
      case ROTATED ->
          new SignedIn(
              accessTokens.issue(
                  rotation.identity(), family, rotation.rotatedAt(), rotation.expiresAt()),
              new IssuedToken(
                  successor, Duration.between(rotation.rotatedAt(), rotation.expiresAt())),
              rotation.identity());
      case REJECTED -> throw unauthenticated();
      case REUSED -> {
        LOG.log(Level.WARNING, "A replaced refresh token came back; session {0} ended", family);
        revokeAccess(List.of(family));
        throw unauthenticated();
      }
    };
  }

  @Override
  public void signOut(String accessToken) {
    Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
    AccessClaims claims = live(accessToken, now);
    // Refresh tokens first: if the second step fails, the access token still works and the customer
    // can repeat the request. The other order would answer 401 and leave the session refreshable.
    Optional<ShardId> shard = guarded(() -> directory.shardOf(claims.customerId()));
    shard.ifPresent(
        id ->
            guarded(
                () ->
                    follow(
                        claims.customerId(),
                        id,
                        store -> store.revokeFamily(claims.customerId(), claims.sessionId(), now),
                        found -> !found)));
    revokeAccess(revocable(claims));
  }

  @Override
  public UUID authenticate(String accessToken) {
    return live(accessToken, clock.instant()).customerId();
  }

  /** Asks the shard that holds the customer's sessions, also while the account moves. */
  private <T> T follow(
      UUID customerId, ShardId first, Function<RefreshSessions, T> ask, Predicate<T> missed) {
    return MovingAccounts.follow(
        first,
        () -> directory.shardOf(customerId),
        shard -> ask.apply(shards.shard(shard)),
        missed);
  }

  /** The claims of an access token that is intact, unexpired and not revoked. */
  private AccessClaims live(String accessToken, Instant now) {
    AccessClaims claims =
        accessTokens.read(accessToken, now).orElseThrow(SessionService::unauthenticated);
    if (guarded(() -> revoked.anyRevoked(revocable(claims)))) {
      throw unauthenticated();
    }
    return claims;
  }

  private static List<UUID> revocable(AccessClaims claims) {
    return List.of(claims.sessionId(), claims.tokenId());
  }

  private void revokeAccess(List<UUID> revocable) {
    guarded(
        () -> {
          revoked.revoke(revocable, settings.accessTtl().plus(REVOCATION_MARGIN));
          return true;
        });
  }

  private String refreshToken(UUID customerId) {
    byte[] secret = new byte[32];
    random.nextBytes(secret);
    return customerId + "." + Base64.getUrlEncoder().withoutPadding().encodeToString(secret);
  }

  private static Optional<UUID> customerOf(String refreshToken) {
    if (refreshToken == null) {
      return Optional.empty();
    }
    var match = REFRESH_TOKEN.matcher(refreshToken);
    return match.matches() ? Optional.of(UUID.fromString(match.group(1))) : Optional.empty();
  }

  private static SessionFailure unauthenticated() {
    return new SessionFailure(Kind.UNAUTHENTICATED, null);
  }

  private static <T> T guarded(Supplier<T> call) {
    try {
      return call.get();
    } catch (RuntimeException ex) {
      throw new SessionFailure(Kind.UNAVAILABLE, ex);
    }
  }
}
