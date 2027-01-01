package io.roomscanner.customer.gateway;

import jakarta.annotation.PreDestroy;
import java.time.Clock;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Scheduler;
import reactor.core.scheduler.Schedulers;

/**
 * Who a request comes from: the access token that Identity sealed, and the store that says whether
 * it was revoked. The session filter and the request limit both decide with this class.
 */
@Component
final class CustomerSessions {
  private static final String CUSTOMER_ROLE = "CUSTOMER";
  private static final Pattern BEARER =
      Pattern.compile("^Bearer ([A-Za-z0-9_.-]+)$", Pattern.CASE_INSENSITIVE);
  private static final Logger log = LoggerFactory.getLogger(CustomerSessions.class);

  private final IdentityAccessTokens tokens;
  private final ReactiveStringRedisTemplate revocations;
  private final Clock clock;
  private final Scheduler redisLookups;

  @Autowired
  CustomerSessions(
      @Value("${roomscanner.gateway.access-key:${ROOMSCANNER_IDENTITY_ACCESS_KEY:}}")
          String accessKey,
      ReactiveStringRedisTemplate revocations) {
    this(accessKey, revocations, Clock.systemUTC());
  }

  /** Without a key no token can be opened, so nobody is signed in. */
  CustomerSessions(String accessKey, ReactiveStringRedisTemplate revocations, Clock clock) {
    this.tokens =
        accessKey.isBlank()
            ? null
            : new IdentityAccessTokens(Base64.getDecoder().decode(accessKey));
    this.revocations = revocations;
    this.clock = clock;
    // Inbox streams reconnect together on restart. Bound the backlog without rejecting a
    // healthy reconnect burst. The deadline below still includes time waiting in this queue.
    this.redisLookups = Schedulers.newBoundedElastic(4, 1_000, "session-redis", 60, true);
  }

  @PreDestroy
  void closeLookups() {
    redisLookups.dispose();
  }

  boolean hasKey() {
    return tokens != null;
  }

  /** Claims of an intact, unexpired token. It can still be revoked or belong to another role. */
  Optional<IdentityAccessTokens.Claims> open(ServerHttpRequest request) {
    return bearer(request)
        .filter(token -> tokens != null)
        .flatMap(token -> tokens.open(token, clock.instant()));
  }

  boolean isCustomer(IdentityAccessTokens.Claims session) {
    return CUSTOMER_ROLE.equals(session.role());
  }

  /** Expiry is asked again after the revocation lookup, which may outlast the token. */
  boolean isExpired(IdentityAccessTokens.Claims session) {
    return session.isExpiredAt(clock.instant());
  }

  /** Present when the store answered; empty when it could not be read. */
  Mono<Optional<Boolean>> isRevoked(IdentityAccessTokens.Claims session) {
    // Lettuce may wait for the initial connection during subscription. Keep both connection
    // acquisition and subscription off the gateway event loop, and include queue time in the limit.
    var keys = List.of(revokedKey(session.sessionId()), revokedKey(session.tokenId()));
    return Mono.defer(() -> revocations.countExistingKeys(keys))
        .subscribeOn(redisLookups)
        .timeout(Duration.ofSeconds(2))
        .map(found -> Optional.of(found > 0))
        .defaultIfEmpty(Optional.empty())
        .onErrorResume(
            unreachable -> {
              log.warn(
                  "Identity revocation store unavailable: {}",
                  unreachable.getClass().getSimpleName());
              return Mono.just(Optional.empty());
            });
  }

  /** The customer whose session is valid now. Empty for everybody else, and when it is unknown. */
  Mono<Optional<UUID>> verifiedCustomer(ServerHttpRequest request) {
    return Mono.justOrEmpty(open(request).filter(this::isCustomer))
        .flatMap(
            session ->
                isRevoked(session)
                    .map(
                        revoked ->
                            revoked.isPresent() && !revoked.get() && !isExpired(session)
                                ? Optional.of(session.customerId())
                                : Optional.<UUID>empty()))
        .defaultIfEmpty(Optional.empty());
  }

  private static String revokedKey(UUID id) {
    return "identity:revoked:" + id;
  }

  static Optional<String> bearer(ServerHttpRequest request) {
    List<String> values = request.getHeaders().get(HttpHeaders.AUTHORIZATION);
    if (values == null || values.size() != 1) {
      return Optional.empty();
    }
    var match = BEARER.matcher(values.getFirst());
    return match.matches() ? Optional.of(match.group(1)) : Optional.empty();
  }
}
